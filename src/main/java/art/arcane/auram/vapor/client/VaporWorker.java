package art.arcane.auram.vapor.client;

import art.arcane.auram.field.FieldFrames;
import art.arcane.auram.field.FieldTicker;
import art.arcane.auram.field.SourceInbox;
import art.arcane.auram.field.VoxelOccupancy;
import art.arcane.auram.field.WindField;
import art.arcane.auram.field.WindTopology;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.List;

final class VaporWorker implements AutoCloseable {
    private static final Logger LOGGER = LogUtils.getLogger();

    private final FieldProbe probe = FieldProbe.create("cpu");
    private VaporVolume volume;
    private final ArrayDeque<VaporCompute.Inputs> computeInputs = new ArrayDeque<>(2);
    private boolean compute;
    private VoxelOccupancy computeOccupancy;
    private BitSet computeOpen;
    private WindTopology computeTopology;
    private boolean computeHasWind;
    private boolean computeStarted;
    private final SourceInbox<VaporVolume.Source> sources = new SourceInbox<>(32);
    private final SourceInbox<WindField.Source> windSources = new SourceInbox<>(32);
    private WindField wind;
    private VoxelOccupancy windOccupancy;
    private final FieldTicker ticker = new FieldTicker("Auram Vapor", this::run);
    private VoxelOccupancy input;
    private VaporErosionSnapshot requestedErosion;
    private VaporErosionSnapshot preparedErosion;
    private VaporVolume.Erosion erosion = VaporVolume.Erosion.CLEAR;
    private VaporWeatherWind weatherWind = VaporWeatherWind.CALM;
    private boolean paused;
    private volatile boolean closed;
    private volatile FieldFrames<VaporVolume.Snapshot> frames = FieldFrames.empty();

    VaporWorker() {
        compute = VaporCompute.available();
        LOGGER.info("Voxel field backend: {}", compute ? "OpenGL compute" : "CPU");
        ticker.start();
    }

    synchronized void submit(VoxelOccupancy occupancy, VaporErosionSnapshot erosion, VaporWeatherWind weatherWind,
                             List<VaporVolume.Source> continuous, boolean paused, List<VaporVolume.Source> additions,
                             List<WindField.Source> windEmitters, List<WindField.Source> gusts) {
        if (closed) return;
        this.input = occupancy;
        this.requestedErosion = erosion;
        this.weatherWind = weatherWind;
        this.paused = paused;
        sources.submit(continuous, additions);
        windSources.submit(windEmitters, gusts);
    }

    synchronized boolean usesCompute() {
        return !closed && compute;
    }

    synchronized VaporCompute.Inputs takeCompute() {
        return closed || paused ? null : computeInputs.pollFirst();
    }

    synchronized void fallBack(VaporCompute.Inputs failed) {
        compute = false;
        restoreSources(failed);
        for (var pending : computeInputs) restoreSources(pending);
        computeInputs.clear();
    }

    private void restoreSources(VaporCompute.Inputs input) {
        sources.submit(sources.continuous(), input.pulses());
        windSources.submit(windSources.continuous(), input.gusts());
    }

    FieldFrames<VaporVolume.Snapshot> frames() {
        return closed ? FieldFrames.empty() : frames;
    }

    private void run() {
        try {
            tick();
        } catch (RuntimeException failure) {
            LOGGER.error("Voxel field simulation stopped after an unexpected error", failure);
            close();
        }
    }

    private void tick() {
        VoxelOccupancy occupancy;
        VaporErosionSnapshot requested;
        VaporWeatherWind outdoorWind;
        List<VaporVolume.Source> pending;
        List<VaporVolume.Source> continuous;
        List<WindField.Source> windEmitters;
        List<WindField.Source> gusts;
        boolean gpu;
        synchronized (this) {
            if (closed || paused || input == null) return;
            gpu = compute;
            if (gpu && computeInputs.size() >= 2) return;
            occupancy = input;
            requested = this.requestedErosion;
            outdoorWind = weatherWind;
            pending = sources.takePulses();
            continuous = sources.continuous();
            windEmitters = windSources.continuous();
            gusts = windSources.takePulses();
        }
        if (gpu) {
            if (!computeStarted && pending.isEmpty() && continuous.isEmpty()
                    && gusts.isEmpty() && windEmitters.isEmpty()) return;
            computeStarted = true;
            prepareCompute(occupancy, this.prepareErosion(requested), outdoorWind, pending, continuous, gusts, windEmitters);
            return;
        }
        if (volume == null && pending.isEmpty() && continuous.isEmpty()
                && gusts.isEmpty() && windEmitters.isEmpty()) return;
        long start = probe == null ? 0 : System.nanoTime();
        if (volume == null) volume = new VaporVolume();
        if (!windEmitters.isEmpty() || !gusts.isEmpty() || wind != null && wind.active()) {
            if (wind == null) wind = new WindField();
            if (occupancy != windOccupancy) {
                wind.step(WindTopology.around(occupancy), windEmitters, gusts);
                windOccupancy = occupancy;
            } else {
                wind.step(wind.topology(), windEmitters, gusts);
            }
        }
        if (probe != null) probe.positionOutlet(occupancy.origin());
        VaporVolume.Snapshot snapshot = volume.step(occupancy, this.prepareErosion(requested), pending, continuous, wind, outdoorWind, probe);
        if (probe != null && probe.measure(start)) probe.log(wind);
        synchronized (this) {
            if (!closed) {
                frames = frames.advance(snapshot);
            }
        }
    }

    private VaporVolume.Erosion prepareErosion(VaporErosionSnapshot requested) {
        if (requested == this.preparedErosion) return this.erosion;
        var prepared = requested == null ? VaporVolume.Erosion.CLEAR : requested.resolve();
        synchronized (this) {
            // Keep the last prepared field if the camera or weather changed while this one was calculated.
            if (!this.closed && this.requestedErosion == requested) {
                this.preparedErosion = requested;
                this.erosion = prepared;
            }
            return this.erosion;
        }
    }

    private void prepareCompute(VoxelOccupancy occupancy, VaporVolume.Erosion erosion, VaporWeatherWind outdoorWind,
                                List<VaporVolume.Source> pulses, List<VaporVolume.Source> emitters,
                                List<WindField.Source> gusts, List<WindField.Source> windEmitters) {
        computeHasWind |= !gusts.isEmpty() || !windEmitters.isEmpty();
        if (occupancy != computeOccupancy) {
            computeOpen = occupancy.updateOpenBlocks(computeOccupancy, computeOpen);
            computeTopology = null;
            computeOccupancy = occupancy;
        }
        if (computeHasWind && computeTopology == null) {
            computeTopology = WindTopology.around(occupancy);
        }
        var commands = new VaporCompute.Inputs(occupancy, computeOpen, computeTopology, erosion, outdoorWind,
                pulses, emitters, gusts, windEmitters);
        synchronized (this) {
            if (closed) return;
            if (compute) computeInputs.addLast(commands);
            else restoreSources(commands);
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        sources.clear();
        windSources.clear();
        computeInputs.clear();
        input = null;
        frames = FieldFrames.empty();
        ticker.close();
    }
}
