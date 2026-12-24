package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.VoxelGrid.Bounds;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.field.VoxelOccupancy;
import art.arcane.auram.field.WindField;
import art.arcane.auram.field.WindTopology;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ReadOnlyBufferException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static art.arcane.auram.field.VoxelGrid.VAPOR;
import static art.arcane.auram.field.VoxelGrid.WIND_BLOCKS;
import static org.lwjgl.opengl.GL43C.*;

/** Render-thread solver. Only sources, terrain changes and small asynchronous reports cross the GL boundary. */
final class VaporCompute implements AutoCloseable {
    private static final int BINDINGS = 8;
    /** Cells a draining solver can hand off per step. Later steps carry any remainder. */
    static final int DRAIN_CAPACITY = 4096;
    private static final int DRAIN_HEADER_INTS = 10;
    private final VoxelGrid grid;
    private final int openWords;
    private static final int WIND_WORDS = WIND_BLOCKS.cells();
    private final int weatherSide;
    private final int windOffset;
    private final int roofOffset;
    private final int additionsOffset;
    private static final int ADDITION_WORDS = 3;
    private static final int VAPOR_WORDS = 4;
    private static final int PROPOSAL_WORDS = 12;
    private static final int WIND_TAIL_TICKS = 280;
    private final int reportInts;
    private final int[] initialReport;

    /** Receives density removed outside the kept bounds, with the context of the step that removed it. */
    @FunctionalInterface
    interface DrainSink {
        void accept(Object context, int cell, float density, float flux);
    }

    record Inputs(VoxelOccupancy occupancy, BitSet open, WindTopology topology, VaporVolume.Erosion erosion,
                  VaporWeatherWind weatherWind,
                  List<VaporVolume.Source> pulses, List<VaporVolume.Source> emitters,
                  List<WindField.Source> gusts, List<WindField.Source> windEmitters) {}

    private final int[] labels = new int[2];
    private final int[] wind = new int[2];
    private final int[] vapor = new int[2];
    private final Report[] reports = {new Report(), new Report(), new Report()};
    private final FieldProbe probe = FieldProbe.create("compute_submit");
    private final VaporPulse pulse;
    private final Int2FloatOpenHashMap additions = new Int2FloatOpenHashMap();
    private final Int2FloatOpenHashMap fluxAdditions = new Int2FloatOpenHashMap();
    private final int[] vaporCapacity = new int[2];
    private int workingCapacity;
    private int inputCapacity;
    private int additionCount;

    private IntBuffer upload;
    private Program windProgram;
    private Program vaporProgram;
    private int links;
    private int windInput;
    private int vaporInput;
    private int proposals;
    private int capacity;
    private int labelIndex;
    private int windIndex;
    private int vaporIndex;
    private int windTail;
    private long sequence;
    private Position origin;
    private VoxelOccupancy occupancy;
    private WindTopology topology;
    private VaporVolume.Erosion weather;
    private VaporWeatherWind.Roof weatherRoof;
    private float[] weatherVectors;
    private Bounds stored = Bounds.EMPTY;
    private Bounds bounds = Bounds.EMPTY;
    private Bounds latestReport = Bounds.EMPTY;
    private long reportSequence = -1;
    private long appliedReport = -1;
    private final Step[] steps = new Step[16];
    private long publishedAt;
    private final DrainSink drainSink;
    private Bounds keep;
    private Object keepContext;

    static boolean available() {
        if (Boolean.getBoolean("auram.vapor.forceCpu")) return false;
        try {
            return GL.getCapabilities().OpenGL43;
        } catch (IllegalStateException noCurrentContext) {
            return false;
        }
    }

    VaporCompute() {
        this(VAPOR);
    }

    VaporCompute(VoxelGrid grid) {
        this(grid, null);
    }

    /** A solver with a sink moves density that leaves {@link #keep} bounds into that sink. */
    VaporCompute(VoxelGrid grid, DrainSink drainSink) {
        this.grid = grid;
        this.drainSink = drainSink;
        this.reportInts = DRAIN_HEADER_INTS + (drainSink == null ? 0 : 3 * DRAIN_CAPACITY);
        this.openWords = (grid.cells() + 31) / 32;
        this.weatherSide = VaporVolume.Erosion.samplesAcross(grid.side());
        int roofSide = VaporWeatherWind.roofSide(grid.side());
        int weatherWindSide = VaporWeatherWind.windSide(roofSide);
        // std430 aligns the weather wind vectors to two words.
        this.windOffset = (weatherSide * weatherSide * weatherSide + 1) & ~1;
        this.roofOffset = windOffset + 2 * weatherWindSide * weatherWindSide;
        this.additionsOffset = roofOffset + roofSide * roofSide;
        this.initialReport = new int[] {grid.side(), grid.side(), grid.side(), 0, 0, 0, 0, 0, 0, 0};
        this.pulse = new VaporPulse(grid);
        this.upload = MemoryUtil.memAllocInt(openWords + WIND_WORDS);
        try (var state = new GlState()) {
            windProgram = new Program("wind.comp", grid.side(), openWords, weatherSide, roofSide, weatherWindSide);
            vaporProgram = new Program("vapor.comp", grid.side(), openWords, weatherSide, roofSide, weatherWindSide);
            for (int i = 0; i < 2; i++) {
                labels[i] = buffer((openWords + WIND_WORDS) * Integer.BYTES, GL_DYNAMIC_DRAW, false);
                wind[i] = buffer(WindTopology.NODES * 4 * Float.BYTES, GL_DYNAMIC_COPY, true);
                vapor[i] = glGenBuffers();
            }
            links = buffer(WindTopology.NODES * Integer.BYTES, GL_DYNAMIC_DRAW, false);
            windInput = buffer(160 * 32, GL_STREAM_DRAW, false);
            vaporInput = glGenBuffers();
            proposals = glGenBuffers();
            capacity = glGenBuffers();
            for (Report report : reports) openReport(report);
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    Bounds bounds() {
        return bounds;
    }

    Position origin() {
        return origin;
    }

    long publishedAt() {
        return publishedAt;
    }

    boolean hasVapor() {
        return !bounds.empty();
    }

    /** Cells outside these grid bounds drain into the sink on later steps. The context returns with them. */
    void keep(Bounds keep, Object context) {
        if (drainSink == null) throw new IllegalStateException("This solver has no drain");
        this.keep = keep;
        this.keepContext = context;
    }

    void step(Inputs input, int volumeTexture) {
        step(input, volumeTexture, 0);
    }

    void step(Inputs input, int volumeTexture, int atlasLayer) {
        long start = probe == null ? 0 : System.nanoTime();
        try (var state = new GlState()) {
            readReports();
            // Only a completed report can be reused after cells have left a moving field.
            if (drainSink != null && Arrays.stream(reports).allMatch(report -> report.fence != 0)) return;
            sequence++;
            Position nextOrigin = input.occupancy.origin();
            Position previousOrigin = origin == null ? nextOrigin : origin;
            int sx = nextOrigin.x() - previousOrigin.x();
            int sy = nextOrigin.y() - previousOrigin.y();
            int sz = nextOrigin.z() - previousOrigin.z();
            boolean changed = input.occupancy != occupancy || input.topology != topology;
            boolean hasWind = windTail > 0 || !input.windEmitters.isEmpty() || !input.gusts.isEmpty();
            boolean hasSources = !input.emitters.isEmpty() || !input.pulses.isEmpty();
            if (changed) uploadTerrain(input);
            if (hasWind && input.topology != null) {
                advanceWind(input, changed, sx, sy, sz);
            }
            // A recenter moves the solver buffers into new texture coordinates. Erase the previous display footprint.
            if ((sx != 0 || sy != 0 || sz != 0) && !stored.empty()) clearDisplay(volumeTexture, atlasLayer);
            origin = nextOrigin;
            topology = input.topology;
            occupancy = input.occupancy;

            if (reportSequence > appliedReport) {
                appliedReport = reportSequence;
                Bounds current = replay(latestReport, reportSequence, sequence - 1, steps, grid.side());
                if (current != null) bounds = current;
            }
            additionCount = 0;
            Bounds added = hasSources ? prepareAdditions(input) : Bounds.EMPTY;
            Step step = new Step(sequence, sx, sy, sz, added);
            steps[(int) (sequence % steps.length)] = step;
            bounds = step.advance(bounds, grid.side());
            if (hasVapor()) advanceVapor(input, volumeTexture, atlasLayer, sx, sy, sz);
            else stored = Bounds.EMPTY;
            if (probe != null && probe.measure(start)) logProbe();
        }
    }

    private void uploadTerrain(Inputs input) {
        labelIndex ^= 1;
        upload.clear();
        writeOpenBlocks(upload, input.open.toLongArray(), openWords);
        if (input.topology != null) input.topology.writeLabels(upload);
        upload.flip();
        upload(labels[labelIndex], 0, upload);
        if (input.topology != null) {
            upload.clear();
            input.topology.writeDescriptors(upload);
            upload.flip();
            upload(links, 0, upload);
        }
    }

    static void writeOpenBlocks(IntBuffer target, long[] words) {
        writeOpenBlocks(target, words, (VAPOR.cells() + 31) / 32);
    }

    private static void writeOpenBlocks(IntBuffer target, long[] words, int openWords) {
        if (target.remaining() < openWords) throw new BufferOverflowException();
        if (target.isReadOnly()) throw new ReadOnlyBufferException();
        if (!target.isDirect() || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN
                || target.order() != ByteOrder.LITTLE_ENDIAN) {
            for (int i = 0; i < openWords; i++) {
                long word = i / 2 < words.length ? words[i / 2] : 0L;
                target.put((int) (word >>> ((i & 1) * 32)));
            }
            return;
        }

        // The compute shader reads low/high uint pairs. Their native layout matches BitSet's longs on this path.
        int start = target.position();
        int pairs = Math.min(words.length, openWords / 2);
        long address = MemoryUtil.memAddress(target);
        MemoryUtil.memLongBuffer(address, pairs).put(words, 0, pairs);
        int copied = pairs * 2;
        if (copied < openWords && pairs < words.length) {
            target.put(start + copied, (int) words[pairs]);
            copied++;
        }
        MemoryUtil.memSet(address + (long) copied * Integer.BYTES, 0, (long) (openWords - copied) * Integer.BYTES);
        target.position(start + openWords);
    }

    private void advanceWind(Inputs input, boolean changed, int sx, int sy, int sz) {
        glUseProgram(windProgram.id);
        bind(0, links);
        bind(3, windInput);
        if (changed && topology != null && windTail > 0) {
            bind(1, wind[windIndex]);
            bind(2, wind[windIndex ^ 1]);
            bind(4, labels[labelIndex ^ 1]);
            glUniform3i(windProgram.shift, sx, sy, sz);
            glUniform1i(windProgram.phase, 1);
            dispatchWind(WindTopology.NODES);
            windIndex ^= 1;
        }
        int gusts = packWind(input.topology, input.gusts);
        if (gusts > 0) {
            bind(2, wind[windIndex]);
            glUniform1i(windProgram.phase, 2);
            glUniform1i(windProgram.sourceCount, gusts);
            dispatchWind(gusts);
        }
        int emitters = packWind(input.topology, input.windEmitters);
        if (gusts > 0 || emitters > 0) windTail = WIND_TAIL_TICKS;
        if (windTail == 0) return;
        glUniform1i(windProgram.phase, 0);
        glUniform1i(windProgram.sourceCount, emitters);
        bind(1, wind[windIndex]);
        bind(2, wind[windIndex ^ 1]);
        dispatchWind(WindTopology.NODES);
        windIndex ^= 1;
        if (--windTail == 0) clear(wind[windIndex]);
    }

    private static void dispatchWind(int nodes) {
        glDispatchCompute((nodes + 127) / 128, 1, 1);
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
    }

    private int packWind(WindTopology terrain, List<WindField.Source> sources) {
        if (sources.isEmpty()) return 0;
        Map<Integer, float[]> merged = new TreeMap<>();
        for (var source : sources) {
            int index = terrain.node(source.position());
            if (index < 0) continue;
            float[] vector = merged.computeIfAbsent(index, ignored -> new float[3]);
            vector[0] += source.x();
            vector[1] += source.y();
            vector[2] += source.z();
        }
        upload.clear();
        for (var entry : merged.entrySet()) {
            float[] vector = entry.getValue();
            upload.put(entry.getKey()).put(0).put(0).put(0);
            upload.put(Float.floatToRawIntBits(vector[0])).put(Float.floatToRawIntBits(vector[1]))
                    .put(Float.floatToRawIntBits(vector[2])).put(0);
        }
        upload.flip();
        if (upload.hasRemaining()) upload(windInput, 0, upload);
        return merged.size();
    }

    private void clearDisplay(int volumeTexture, int atlasLayer) {
        glUseProgram(vaporProgram.id);
        glBindImageTexture(0, volumeTexture, 0, true, 0, GL_WRITE_ONLY, GL_RGBA8);
        glUniform3i(vaporProgram.regionMin, stored.minX(), stored.minY(), stored.minZ());
        glUniform1i(vaporProgram.atlasLayer, atlasLayer);
        glUniform1i(vaporProgram.phase, 3);
        glDispatchCompute((stored.maxX() - stored.minX()) / 4, (stored.maxY() - stored.minY()) / 4,
                (stored.maxZ() - stored.minZ()) / 4);
        glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
    }

    private void advanceVapor(Inputs input, int volumeTexture, int atlasLayer, int sx, int sy, int sz) {
        ensureInputCapacity();
        updateWeather(input.erosion);
        updateWeatherWind(input.weatherWind);
        uploadAdditions();
        Bounds padded = bounds.expand(grid.side());
        Bounds region = new Bounds(padded.minX() & ~3, padded.minY() & ~3, padded.minZ() & ~3,
                (padded.maxX() + 3) & ~3, (padded.maxY() + 3) & ~3, (padded.maxZ() + 3) & ~3);
        ensureWorkingCapacity(region.cells());
        Report report = reserveReport();
        glUseProgram(vaporProgram.id);
        bind(0, labels[labelIndex]);
        bind(1, wind[windIndex]);
        bind(2, vapor[vaporIndex]);
        bind(3, vapor[vaporIndex ^ 1]);
        bind(4, proposals);
        bind(5, capacity);
        bind(6, vaporInput);
        bind(7, report.buffer);
        glUniform1i(vaporProgram.atlasLayer, atlasLayer);
        glUniform1i(vaporProgram.additionCount, additionCount);
        glUniform4i(vaporProgram.planetGrid, origin.x(), origin.y(), origin.z(), input.occupancy.planet() ? 1 : 0);
        glUniform1i(vaporProgram.hasWind, windTail > 0 ? 1 : 0);
        boolean outdoors = input.weatherWind.active();
        glUniform1i(vaporProgram.hasWeatherWind, outdoors ? 1 : 0);
        if (outdoors) {
            var roof = input.weatherWind.roof();
            glUniform3i(vaporProgram.weatherOrigin, origin.x() - roof.x(), origin.y(), origin.z() - roof.z());
        }
        glUniform3i(vaporProgram.shift, sx, sy, sz);
        glUniform3i(vaporProgram.regionMin, region.minX(), region.minY(), region.minZ());
        glUniform3i(vaporProgram.regionMax, region.maxX(), region.maxY(), region.maxZ());
        glUniform3i(vaporProgram.previousMin, stored.minX(), stored.minY(), stored.minZ());
        glUniform3i(vaporProgram.previousMax, stored.maxX(), stored.maxY(), stored.maxZ());
        if (probe != null) probe.positionOutlet(origin);
        glUniform1i(vaporProgram.outletInside, probe == null ? -1 : probe.inlet());
        glUniform1i(vaporProgram.outletOutside, probe == null ? -1 : probe.outlet());
        boolean draining = drainSink != null && keep != null;
        glUniform1i(vaporProgram.hasKeep, draining ? 1 : 0);
        if (draining) {
            glUniform3i(vaporProgram.keepMin, keep.minX(), keep.minY(), keep.minZ());
            glUniform3i(vaporProgram.keepMax, keep.maxX(), keep.maxY(), keep.maxZ());
        }
        glBindImageTexture(0, volumeTexture, 0, true, 0, GL_WRITE_ONLY, GL_RGBA8);
        for (int phase = 0; phase < 3; phase++) {
            glUniform1i(vaporProgram.phase, phase);
            glDispatchCompute((region.maxX() - region.minX()) / 4, (region.maxY() - region.minY()) / 4,
                    (region.maxZ() - region.minZ()) / 4);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
        }
        glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT
                | (report.mapped == null ? 0 : GL44C.GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT));
        vaporIndex ^= 1;
        stored = region;
        publishedAt = System.nanoTime();
        report.sequence = sequence;
        report.context = draining ? keepContext : null;
        report.fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    private Bounds prepareAdditions(Inputs input) {
        additionCount = 0;
        for (var source : input.pulses) addSource(source, input.open);
        for (var source : input.emitters) addSource(source, input.open);
        additionCount = additions.size();
        Bounds added = Bounds.EMPTY;
        for (int index : additions.keySet()) {
            int x = index % grid.side();
            int y = index / grid.side() % grid.side();
            int z = index / (grid.side() * grid.side());
            added = added.include(x, y, z);
        }
        return added;
    }

    /** What one step can do to the region that holds vapor. */
    record Step(long sequence, int shiftX, int shiftY, int shiftZ, Bounds added) {
        Bounds advance(Bounds region, int side) {
            Bounds next = region.translateClipped(-shiftX, -shiftY, -shiftZ, side);
            if (!next.empty()) next = next.expand(side);
            return added.empty() ? next : next.union(added).expand(side);
        }
    }

    /**
     * Brings a report forward over the steps taken since. The GPU often answers more than one step late at low frame
     * rates. Without this the region would only ever grow, and every pass over it would cost more.
     *
     * @return null when a step in between is no longer known
     */
    static Bounds replay(Bounds reported, long after, long until, Step[] steps, int side) {
        for (long sequence = after + 1; sequence <= until; sequence++) {
            Step step = steps[(int) (sequence % steps.length)];
            if (step == null || step.sequence != sequence) return null;
            reported = step.advance(reported, side);
        }
        return reported;
    }

    private void addSource(VaporVolume.Source source, BitSet open) {
        pulse.visit(source, origin, open, (index, density) -> {
            if (density <= 0) return;
            additions.addTo(index, density);
            if (source.flux()) fluxAdditions.addTo(index, density);
        });
    }

    private void uploadAdditions() {
        if (additionCount == 0) return;
        int[] cells = additions.keySet().toIntArray();
        Arrays.sort(cells);
        upload.clear();
        for (int index : cells) {
            upload.put(index).put(Float.floatToRawIntBits(additions.get(index)))
                    .put(Float.floatToRawIntBits(fluxAdditions.get(index)));
        }
        additions.clear();
        fluxAdditions.clear();
        upload.flip();
        upload(vaporInput, additionsOffset * Integer.BYTES, upload);
    }

    private void ensureInputCapacity() {
        int words = additionsOffset + additionCount * ADDITION_WORDS;
        if (words <= inputCapacity) return;
        inputCapacity = grownCapacity(words);
        allocate(vaporInput, inputCapacity * Integer.BYTES, GL_DYNAMIC_DRAW);
        if (upload.capacity() < inputCapacity) upload = MemoryUtil.memRealloc(upload, inputCapacity);
        weather = null;
        weatherRoof = null;
        weatherVectors = null;
    }

    private void ensureWorkingCapacity(int cells) {
        int next = vaporIndex ^ 1;
        if (stored.empty() && vaporCapacity[vaporIndex] == 0) {
            // The first step has no previous density, but the shader still binds the buffer.
            allocate(vapor[vaporIndex], VAPOR_WORDS * Float.BYTES, GL_DYNAMIC_COPY);
            vaporCapacity[vaporIndex] = 1;
        }
        if (cells > vaporCapacity[next]) {
            vaporCapacity[next] = grownCapacity(cells);
            allocate(vapor[next], vaporCapacity[next] * VAPOR_WORDS * Float.BYTES, GL_DYNAMIC_COPY);
        }
        if (cells > workingCapacity) {
            workingCapacity = grownCapacity(cells);
            allocate(proposals, workingCapacity * PROPOSAL_WORDS * Float.BYTES, GL_DYNAMIC_COPY);
            allocate(capacity, workingCapacity * Float.BYTES, GL_DYNAMIC_COPY);
        }
    }

    private static int grownCapacity(int count) {
        return Integer.highestOneBit(count - 1) << 1;
    }

    private void updateWeather(VaporVolume.Erosion updated) {
        if (updated == weather) return;
        upload.clear();
        int step = 1 << VaporVolume.Erosion.SHIFT;
        for (int z = 0; z < weatherSide; z++) {
            for (int y = 0; y < weatherSide; y++) {
                for (int x = 0; x < weatherSide; x++) {
                    upload.put(Float.floatToRawIntBits(updated.at(x * step, y * step, z * step)));
                }
            }
        }
        upload.flip();
        upload(vaporInput, 0, upload);
        weather = updated;
    }

    private void updateWeatherWind(VaporWeatherWind updated) {
        if (!updated.active()) return;
        if (updated.roof() != weatherRoof) {
            upload.clear();
            upload.put(updated.roof().firstExposedY()).flip();
            upload(vaporInput, roofOffset * Integer.BYTES, upload);
            weatherRoof = updated.roof();
        }
        if (updated.vectors() != weatherVectors) {
            upload.clear();
            for (float component : updated.vectors()) upload.put(Float.floatToRawIntBits(component));
            upload.flip();
            upload(vaporInput, windOffset * Integer.BYTES, upload);
            weatherVectors = updated.vectors();
        }
    }

    /** Deliver completed leaks even after a ship has moved out of view. */
    boolean finishDrains() {
        if (Arrays.stream(reports).noneMatch(report -> report.context != null)) return true;
        int previous = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        try {
            readReports();
        } finally {
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, previous);
        }
        return Arrays.stream(reports).noneMatch(report -> report.context != null);
    }

    private void readReports() {
        for (Report report : reports) {
            if (report.fence == 0) continue;
            int status = glClientWaitSync(report.fence, GL_SYNC_FLUSH_COMMANDS_BIT, 0);
            if (status == GL_TIMEOUT_EXPIRED) continue;
            glDeleteSync(report.fence);
            report.fence = 0;
            if (status == GL_WAIT_FAILED && report.context == null) continue;
            readReport(report);
        }
    }

    private void readReport(Report report) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer data = stack.mallocInt(DRAIN_HEADER_INTS);
            if (report.mapped != null) {
                data.put(0, report.mapped, 0, DRAIN_HEADER_INTS);
            } else {
                glBindBuffer(GL_SHADER_STORAGE_BUFFER, report.buffer);
                glGetBufferSubData(GL_SHADER_STORAGE_BUFFER, 0, data);
            }
            if (report.context != null) readDrain(report, data.get(8));
            if (probe != null) probe.reportComputeFlux((data.get(6) - data.get(7)) / 16777216.0);
            if (report.sequence <= reportSequence) return;
            latestReport = data.get(0) >= data.get(3) ? Bounds.EMPTY
                    : new Bounds(data.get(0), data.get(1), data.get(2), data.get(3), data.get(4), data.get(5));
            reportSequence = report.sequence;
        }
    }

    private void readDrain(Report report, int count) {
        int entries = Math.min(count, DRAIN_CAPACITY);
        Object context = report.context;
        report.context = null;
        if (entries <= 0) return;
        IntBuffer cells = MemoryUtil.memAllocInt(entries * 3);
        try {
            if (report.mapped != null) cells.put(0, report.mapped, DRAIN_HEADER_INTS, entries * 3);
            else glGetBufferSubData(GL_SHADER_STORAGE_BUFFER, (long) DRAIN_HEADER_INTS * Integer.BYTES, cells);
            for (int i = 0; i < entries; i++) {
                drainSink.accept(context, cells.get(3 * i), Float.intBitsToFloat(cells.get(3 * i + 1)),
                        Float.intBitsToFloat(cells.get(3 * i + 2)));
            }
        } finally {
            MemoryUtil.memFree(cells);
        }
    }

    private void logProbe() {
        Position position = probe.windPosition();
        int node = position == null || topology == null ? -1 : topology.node(position);
        if (node < 0 || windTail == 0) {
            probe.log(0, 0, 0);
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var vector = stack.mallocFloat(4);
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, wind[windIndex]);
            glGetBufferSubData(GL_SHADER_STORAGE_BUFFER, (long) node * 4 * Float.BYTES, vector);
            probe.log(vector.get(0), vector.get(1), vector.get(2));
        }
    }

    private Report reserveReport() {
        Report selected = reports[0];
        for (Report report : reports) {
            // Give up the newest report when none is free. Replacing the oldest would keep any from ever arriving.
            if (report.fence == 0 || report.sequence > selected.sequence) selected = report;
            if (report.fence == 0) break;
        }
        if (selected.fence != 0) {
            glDeleteSync(selected.fence);
            // Replace the buffer instead of waiting for the previous report.
            glDeleteBuffers(selected.buffer);
            openReport(selected);
        }
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, selected.buffer);
        glBufferSubData(GL_SHADER_STORAGE_BUFFER, 0, initialReport);
        return selected;
    }

    /** Maps the report where the driver allows it, so that reading one needs no GL call once its fence has passed. */
    private void openReport(Report report) {
        int bytes = reportInts * Integer.BYTES;
        report.mapped = null;
        if (GL.getCapabilities().glBufferStorage == 0) {
            report.buffer = buffer(bytes, GL_STREAM_READ, false);
            return;
        }
        int access = GL_MAP_READ_BIT | GL44C.GL_MAP_PERSISTENT_BIT | GL44C.GL_MAP_COHERENT_BIT;
        report.buffer = glGenBuffers();
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, report.buffer);
        GL44C.glBufferStorage(GL_SHADER_STORAGE_BUFFER, bytes, access | GL44C.GL_DYNAMIC_STORAGE_BIT);
        ByteBuffer mapped = glMapBufferRange(GL_SHADER_STORAGE_BUFFER, 0, bytes, access);
        if (mapped == null) throw new IllegalStateException("Could not map a voxel field report");
        report.mapped = mapped.order(ByteOrder.nativeOrder()).asIntBuffer();
    }

    private static int buffer(int bytes, int usage, boolean initialize) {
        int buffer = glGenBuffers();
        allocate(buffer, bytes, usage);
        if (initialize) clear(buffer);
        return buffer;
    }

    private static void allocate(int buffer, int bytes, int usage) {
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffer);
        glBufferData(GL_SHADER_STORAGE_BUFFER, bytes, usage);
        if (glGetBufferParameteri(GL_SHADER_STORAGE_BUFFER, GL_BUFFER_SIZE) != bytes) {
            throw new IllegalStateException("Could not allocate " + bytes + " bytes for the voxel field");
        }
    }

    private static void clear(int buffer) {
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffer);
        glClearBufferData(GL_SHADER_STORAGE_BUFFER, GL_R32UI, GL_RED_INTEGER, GL_UNSIGNED_INT, (ByteBuffer) null);
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
    }

    private static void bind(int index, int buffer) {
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, index, buffer);
    }

    private static void upload(int buffer, int offset, IntBuffer data) {
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffer);
        glBufferSubData(GL_SHADER_STORAGE_BUFFER, offset, data);
    }

    @Override
    public void close() {
        for (Report report : reports) {
            if (report.fence != 0) glDeleteSync(report.fence);
            glDeleteBuffers(report.buffer);
        }
        glDeleteBuffers(labels);
        glDeleteBuffers(wind);
        glDeleteBuffers(vapor);
        glDeleteBuffers(links);
        glDeleteBuffers(windInput);
        glDeleteBuffers(vaporInput);
        glDeleteBuffers(proposals);
        glDeleteBuffers(capacity);
        if (windProgram != null) glDeleteProgram(windProgram.id);
        if (vaporProgram != null) glDeleteProgram(vaporProgram.id);
        MemoryUtil.memFree(upload);
    }

    private static final class Report {
        int buffer;
        IntBuffer mapped;
        long fence;
        long sequence;
        Object context;
    }

    private static final class Program {
        final int id;
        final int phase;
        final int atlasLayer;
        final int shift;
        final int sourceCount;
        final int additionCount;
        final int hasWind;
        final int hasWeatherWind;
        final int planetGrid;
        final int weatherOrigin;
        final int regionMin;
        final int regionMax;
        final int previousMin;
        final int previousMax;
        final int outletInside;
        final int outletOutside;
        final int hasKeep;
        final int keepMin;
        final int keepMax;

        Program(String name, int side, int openWords, int weatherSide, int roofSide, int windSide) {
            id = compile(name, side, openWords, weatherSide, roofSide, windSide);
            phase = glGetUniformLocation(id, "phase");
            atlasLayer = glGetUniformLocation(id, "atlasLayer");
            shift = glGetUniformLocation(id, "shift");
            sourceCount = glGetUniformLocation(id, "sourceCount");
            additionCount = glGetUniformLocation(id, "additionCount");
            hasWind = glGetUniformLocation(id, "hasWind");
            hasWeatherWind = glGetUniformLocation(id, "hasWeatherWind");
            planetGrid = glGetUniformLocation(id, "planetGrid");
            weatherOrigin = glGetUniformLocation(id, "weatherOrigin");
            regionMin = glGetUniformLocation(id, "regionMin");
            regionMax = glGetUniformLocation(id, "regionMax");
            previousMin = glGetUniformLocation(id, "previousMin");
            previousMax = glGetUniformLocation(id, "previousMax");
            outletInside = glGetUniformLocation(id, "outletInside");
            outletOutside = glGetUniformLocation(id, "outletOutside");
            hasKeep = glGetUniformLocation(id, "hasKeep");
            keepMin = glGetUniformLocation(id, "keepMin");
            keepMax = glGetUniformLocation(id, "keepMax");
        }

        private static int compile(String name, int side, int openWords, int weatherSide, int roofSide, int windSide) {
            String source;
            try (InputStream input = VaporCompute.class.getResourceAsStream("/assets/auram/shaders/fields/" + name)) {
                if (input == null) throw new IOException("Missing shader resource " + name);
                source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                throw new IllegalStateException("Could not load " + name, failure);
            }
            int shader = glCreateShader(GL_COMPUTE_SHADER);
            try {
                int header = source.indexOf('\n') + 1;
                String dimensions = "#define VAPOR_SIDE " + side
                        + "\n#define VAPOR_OPEN_WORDS " + openWords
                        + "\n#define WIND_BLOCK_SIDE " + WIND_BLOCKS.side()
                        + "\n#define WIND_SIDE " + WindTopology.GRID.side()
                        + "\n#define WEATHER_SIDE " + weatherSide
                        + "\n#define WEATHER_SHIFT " + VaporVolume.Erosion.SHIFT
                        + "\n#define WEATHER_WIND_SIDE " + windSide
                        + "\n#define WEATHER_ROOF_SIDE " + roofSide
                        + "\n#define WEATHER_FORCE " + VaporWeatherWind.FORCE
                        + "\n#define VAPOR_DRAIN_CAPACITY " + DRAIN_CAPACITY + "\n";
                glShaderSource(shader, source.substring(0, header) + dimensions + source.substring(header));
                glCompileShader(shader);
                if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
                    throw new IllegalStateException(name + " compile failed: " + glGetShaderInfoLog(shader));
                }
                int program = glCreateProgram();
                glAttachShader(program, shader);
                glLinkProgram(program);
                if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) {
                    String log = glGetProgramInfoLog(program);
                    glDeleteProgram(program);
                    throw new IllegalStateException(name + " link failed: " + log);
                }
                glDetachShader(program, shader);
                return program;
            } finally {
                glDeleteShader(shader);
            }
        }
    }

    private static final class GlState implements AutoCloseable {
        private final int program = glGetInteger(GL_CURRENT_PROGRAM);
        private final int buffer = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        private final int[] bindings = new int[BINDINGS];
        private final long[] offsets = new long[BINDINGS];
        private final long[] sizes = new long[BINDINGS];
        private final int image = glGetIntegeri(GL_IMAGE_BINDING_NAME, 0);
        private final int level = glGetIntegeri(GL_IMAGE_BINDING_LEVEL, 0);
        private final boolean layered = glGetIntegeri(GL_IMAGE_BINDING_LAYERED, 0) != 0;
        private final int layer = glGetIntegeri(GL_IMAGE_BINDING_LAYER, 0);
        private final int access = glGetIntegeri(GL_IMAGE_BINDING_ACCESS, 0);
        private final int format = glGetIntegeri(GL_IMAGE_BINDING_FORMAT, 0);

        GlState() {
            for (int i = 0; i < BINDINGS; i++) {
                bindings[i] = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i);
                if (bindings[i] != 0) {
                    offsets[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i);
                    sizes[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i);
                }
            }
        }

        @Override
        public void close() {
            glUseProgram(program);
            for (int i = 0; i < BINDINGS; i++) {
                if (sizes[i] == 0) bind(i, bindings[i]);
                else glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, bindings[i], offsets[i], sizes[i]);
            }
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffer);
            if (image == 0) glBindImageTexture(0, 0, 0, false, 0, GL_READ_ONLY, GL_RGBA8);
            else glBindImageTexture(0, image, level, layered, layer, access, format);
        }
    }
}
