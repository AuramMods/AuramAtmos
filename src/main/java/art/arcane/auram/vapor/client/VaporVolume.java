package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelOccupancy;
import art.arcane.auram.field.WindField;
import art.arcane.auram.field.VoxelGrid.Bounds;
import art.arcane.auram.field.VoxelGrid.Position;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import static art.arcane.auram.field.VoxelGrid.VAPOR;

/** The worker-owned density field. Positions and bounds are in world blocks. */
final class VaporVolume {
    static final int SIDE = VAPOR.side();
    static final int CELLS = VAPOR.cells();
    private static final float MAX_DENSITY = 1.0f;
    private static final float RETENTION = 0.975f;
    private static final float MIN_DENSITY = 0.001f;
    private static final float UP = 0.36f;
    private static final float DOWN = 0.025f;
    private static final float SIDEWAYS = 0.09f;
    private static final float TRANSPORT_RATE = UP + DOWN + 4 * SIDEWAYS;
    private static final int PLANE = SIDE * SIDE;

    static final class Erosion {
        static final int SHIFT = 3;
        static final int SIDE_SAMPLES = samplesAcross(SIDE);
        static final Erosion CLEAR = new Erosion(0, null);
        private final int samplesAcross;
        private final float[] retention;

        private Erosion(int samplesAcross, float[] retention) {
            this.samplesAcross = samplesAcross;
            this.retention = retention;
        }

        @FunctionalInterface
        interface Lingering {
            float at(int x, int y, int z);
        }

        static Erosion sample(Lingering lingering) {
            return sample(SIDE, lingering);
        }

        static Erosion sample(int side, Lingering lingering) {
            int samples = samplesAcross(side);
            float[] retention = new float[samples * samples * samples];
            int index = 0;
            for (int z = 0; z < samples; z++) {
                for (int y = 0; y < samples; y++) {
                    for (int x = 0; x < samples; x++) {
                        float value = lingering.at(sampleOffset(x, side), sampleOffset(y, side), sampleOffset(z, side));
                        retention[index++] = retentionFor(value);
                    }
                }
            }
            return new Erosion(samples, retention);
        }

        static Erosion layered(java.util.function.IntToDoubleFunction dryAt,
                               java.util.function.IntToDoubleFunction wetAt, BitSet rain) {
            int side = SIDE_SAMPLES;
            float[] retention = new float[side * side * side];
            for (int y = 0; y < side; y++) {
                int height = sampleOffset(y);
                float dry = retentionFor((float) dryAt.applyAsDouble(height));
                float wet = rain == null ? dry : retentionFor((float) wetAt.applyAsDouble(height));
                for (int z = 0; z < side; z++) {
                    int start = side * (y + side * z);
                    Arrays.fill(retention, start, start + side, dry);
                    if (wet != dry) {
                        for (int i = start; i < start + side; i++) {
                            if (rain.get(i)) retention[i] = wet;
                        }
                    }
                }
            }
            return new Erosion(side, retention);
        }

        static int samplesAcross(int side) {
            return ((side - 1) >> SHIFT) + 1;
        }

        static int sampleOffset(int index) {
            return sampleOffset(index, SIDE);
        }

        private static int sampleOffset(int index, int side) {
            return Math.min(side - 1, (index << SHIFT) + (1 << (SHIFT - 1)));
        }

        static float retentionFor(float lingering) {
            float clamped = Math.max(0.0f, Math.min(lingering, 1.0f));
            // A half-strength erosion rate doubles the original exponential decay time.
            return (float) Math.pow(RETENTION, 1.0f - clamped);
        }

        float at(int x, int y, int z) {
            return retention == null ? RETENTION :
                    retention[(x >> SHIFT) + samplesAcross * ((y >> SHIFT) + samplesAcross * (z >> SHIFT))];
        }
    }

    record Source(Position position, float density, int radius, boolean flux) {
        Source(Position position, float density, int radius) {
            this(position, density, radius, false);
        }

        Source {
            if (!Float.isFinite(density) || density < 0.0f || density > 1.0f || radius < 0 || radius > 12) {
                throw new IllegalArgumentException("Vapor density must be 0–1 and radius must be 0–12 blocks");
            }
        }
    }

    // Published arrays are private and never reused or mutated by the worker.
    static final class Snapshot {
        final Position origin;
        final Bounds bounds;
        private final Bounds storage;
        private final byte[] density;
        private final byte[] flux;
        private final BitSet open;

        private Snapshot(Position origin, Bounds bounds, Bounds storage, byte[] density, byte[] flux, BitSet open) {
            this.origin = origin;
            this.bounds = bounds;
            this.storage = storage;
            this.density = density;
            this.flux = flux;
            this.open = open;
        }

        int density(int x, int y, int z) {
            return storage.contains(x, y, z) ? Byte.toUnsignedInt(density[storage.index(x, y, z)]) : 0;
        }

        int flux(int x, int y, int z) {
            return flux != null && storage.contains(x, y, z)
                    ? Byte.toUnsignedInt(flux[storage.index(x, y, z)]) : 0;
        }

        Bounds boundsAt(Position reference) {
            return bounds.translateClipped(origin.x() - reference.x(), origin.y() - reference.y(),
                    origin.z() - reference.z(), SIDE);
        }

        boolean open(int index) {
            return open.get(index);
        }
    }

    private static final class DensityBuffer {
        private static final int PAGE_SHIFT = 10;
        private static final int PAGE_SIZE = 1 << PAGE_SHIFT;
        private static final int PAGE_MASK = PAGE_SIZE - 1;
        private final float[][] pages = new float[(CELLS + PAGE_MASK) >> PAGE_SHIFT][];
        private final float[][] fluxPages = new float[pages.length][];

        float get(int index) {
            return get(pages, index);
        }

        float flux(int index) {
            return get(fluxPages, index);
        }

        private static float get(float[][] pages, int index) {
            float[] page = pages[index >> PAGE_SHIFT];
            return page == null ? 0.0f : page[index & PAGE_MASK];
        }

        void set(int index, float value) {
            set(pages, index, value);
        }

        void setFlux(int index, float value) {
            set(fluxPages, index, value);
        }

        private static void set(float[][] pages, int index, float value) {
            int number = index >> PAGE_SHIFT;
            float[] page = pages[number];
            if (page == null) {
                if (value == 0.0f) return;
                pages[number] = page = new float[PAGE_SIZE];
            }
            page[index & PAGE_MASK] = value;
        }

        void clear() {
            clear(pages);
            clear(fluxPages);
        }

        private static void clear(float[][] pages) {
            for (float[] page : pages) {
                if (page != null) Arrays.fill(page, 0.0f);
            }
        }
    }

    @FunctionalInterface
    interface FlowMeter {
        void accept(int from, int to, float amount);
    }

    private final float[] windVector = new float[3];
    private final VaporPulse pulse = new VaporPulse();
    private VoxelOccupancy occupancy;
    private BitSet open;
    private DensityBuffer density = new DensityBuffer();
    private DensityBuffer display = new DensityBuffer();
    private DensityBuffer next = new DensityBuffer();
    private DensityBuffer shiftedDisplay;
    private Bounds active = Bounds.EMPTY;

    Snapshot step(VoxelOccupancy updated, Erosion erosion, List<Source> pulses, List<Source> emitters) {
        return step(updated, erosion, pulses, emitters, null, null);
    }

    Snapshot step(VoxelOccupancy updated, Erosion erosion, List<Source> pulses, List<Source> emitters,
                  WindField wind, FlowMeter meter) {
        return step(updated, erosion, pulses, emitters, wind, VaporWeatherWind.CALM, meter);
    }

    Snapshot step(VoxelOccupancy updated, Erosion erosion, List<Source> pulses, List<Source> emitters,
                  WindField wind, VaporWeatherWind outdoorWind, FlowMeter meter) {
        updateOccupancy(updated);
        if (!active.empty()) spread(erosion, wind != null && wind.active() ? wind : null, outdoorWind, meter);
        for (Source pulse : pulses) inject(pulse);
        for (Source emitter : emitters) inject(emitter);
        if (active.empty()) return null;
        return capture();
    }

    private void spread(Erosion erosion, WindField wind, VaporWeatherWind outdoorWind, FlowMeter meter) {
        next.clear();
        Bounds area = active;
        // Reserve space for the density that already occupies each cell after erosion.
        for (int z = area.minZ(); z < area.maxZ(); z++) {
            for (int y = area.minY(); y < area.maxY(); y++) {
                for (int x = area.minX(); x < area.maxX(); x++) {
                    int index = index(x, y, z);
                    float retention = erosion.at(x, y, z);
                    float amount = density.get(index) * retention;
                    if (amount < MIN_DENSITY) amount = 0.0f;
                    float flux = amount == 0.0f ? 0.0f : density.flux(index) * retention;
                    density.set(index, amount);
                    next.set(index, amount);
                    density.setFlux(index, flux);
                    next.setFlux(index, flux);
                }
            }
        }
        boolean hasWind = wind != null || outdoorWind.active();
        // Upper cells can free space before lower cells try to rise into it.
        for (int y = area.maxY() - 1; y >= area.minY(); y--) {
            for (int z = area.minZ(); z < area.maxZ(); z++) {
                for (int x = area.minX(); x < area.maxX(); x++) {
                    int index = index(x, y, z);
                    float amount = density.get(index);
                    if (amount == 0.0f) continue;
                    if (!hasWind || !offerWind(index, x, y, z, amount, wind, outdoorWind, meter)) {
                        offer(index, x, y, z, amount, 0, 0, 0, meter);
                    }
                }
            }
        }
        DensityBuffer old = density;
        density = next;
        next = old;
        active = area.expand(SIDE);
    }

    private boolean offerWind(int from, int x, int y, int z, float amount, WindField wind,
                              VaporWeatherWind outdoorWind, FlowMeter meter) {
        var vaporOrigin = occupancy.origin();
        if (wind == null) {
            Arrays.fill(windVector, 0.0f);
        } else {
            var windOrigin = wind.topology().origin();
            wind.sample(x + vaporOrigin.x() - windOrigin.x(), y + vaporOrigin.y() - windOrigin.y(),
                    z + vaporOrigin.z() - windOrigin.z(), windVector);
        }
        if (outdoorWind.active()) outdoorWind.addForce(vaporOrigin, x, y, z, windVector);
        float wx = windVector[0], wy = windVector[1], wz = windVector[2];
        float lengthSquared = wx * wx + wy * wy + wz * wz;
        if (lengthSquared < WindField.MIN_WIND * WindField.MIN_WIND) return false;

        float bias = Math.min(0.98f, 5.0f * (float) Math.sqrt(lengthSquared));
        float directed = amount * bias * (TRANSPORT_RATE + 0.24f * bias)
                / (Math.abs(wx) + Math.abs(wy) + Math.abs(wz));
        offer(from, x, y, z, amount * (1 - bias), wx * directed, wy * directed, wz * directed, meter);
        return true;
    }

    private void offer(int from, int x, int y, int z, float amount, float east, float up, float south, FlowMeter meter) {
        int face = 0;
        if (occupancy.planet()) {
            var origin = occupancy.origin();
            face = VaporPlanet.owner(origin.x() + x, origin.y() + y, origin.z() + z);
        }
        if (y + 1 < SIDE) transfer(from, from + SIDE, amount * buoyancy(face, 0, 2) + Math.max(0, up), meter);
        if (y > 0) transfer(from, from - SIDE, amount * buoyancy(face, 2, 0) + Math.max(0, -up), meter);
        if (x + 1 < SIDE) transfer(from, from + 1, amount * buoyancy(face, 1, 3) + Math.max(0, east), meter);
        if (x > 0) transfer(from, from - 1, amount * buoyancy(face, 3, 1) + Math.max(0, -east), meter);
        if (z + 1 < SIDE) transfer(from, from + PLANE, amount * buoyancy(face, 4, 5) + Math.max(0, south), meter);
        if (z > 0) transfer(from, from - PLANE, amount * buoyancy(face, 5, 4) + Math.max(0, -south), meter);
    }

    private static float buoyancy(int face, int outward, int inward) {
        return face == outward ? UP : face == inward ? DOWN : SIDEWAYS;
    }

    private void transfer(int from, int to, float offered, FlowMeter meter) {
        if (!open.get(to)) return;
        float accepted = acceptedTransfer(offered, next.get(to));
        if (accepted == 0.0f) return;
        next.set(to, next.get(to) + accepted);
        next.set(from, next.get(from) - accepted);
        float flux = density.flux(from);
        if (flux > 0.0f) {
            float carried = accepted * (flux / density.get(from));
            next.setFlux(to, next.flux(to) + carried);
            next.setFlux(from, Math.max(0.0f, next.flux(from) - carried));
        }
        if (meter != null) meter.accept(from, to, accepted);
    }

    static float acceptedTransfer(float offered, float destination) {
        return Math.min(offered, Math.max(0.0f, MAX_DENSITY - destination));
    }

    private void inject(Source source) {
        pulse.visit(source, occupancy.origin(), open, (index, amount) -> add(index, amount, source.flux()));
    }

    private void add(int index, float amount, boolean flux) {
        int x = index % SIDE, y = index / SIDE % SIDE, z = index / PLANE;
        float previous = density.get(index);
        float accepted = acceptedTransfer(amount, previous);
        density.set(index, previous + accepted);
        if (flux) density.setFlux(index, density.flux(index) + accepted);
        active = active.include(x, y, z);
    }

    private Snapshot capture() {
        byte[] pixels = null;
        byte[] fluxPixels = null;
        Bounds live = Bounds.EMPTY;
        Bounds visible = Bounds.EMPTY;
        for (int z = active.minZ(); z < active.maxZ(); z++) {
            for (int y = active.minY(); y < active.maxY(); y++) {
                for (int x = active.minX(); x < active.maxX(); x++) {
                    int index = index(x, y, z);
                    float target = density.get(index);
                    float previous = display.get(index);
                    // About 94% of a held increase becomes visible in one second at 20 Hz.
                    float blend = target > previous ? 0.13f : 0.25f;
                    float value = previous + (target - previous) * blend;
                    if (value < MIN_DENSITY) value = 0.0f;
                    float previousFlux = display.flux(index);
                    float shownFlux = value == 0.0f ? 0.0f
                            : Math.min(value, previousFlux + (density.flux(index) - previousFlux) * blend);
                    display.set(index, value);
                    display.setFlux(index, shownFlux);
                    int packed = Math.round(value * 255.0f);
                    if (packed != 0) {
                        if (pixels == null) pixels = new byte[active.cells()];
                        int pixel = active.index(x, y, z);
                        pixels[pixel] = (byte) packed;
                        int packedFlux = Math.round(shownFlux * 255.0f);
                        if (packedFlux != 0) {
                            if (fluxPixels == null) fluxPixels = new byte[pixels.length];
                            fluxPixels[pixel] = (byte) packedFlux;
                        }
                        visible = visible.include(x, y, z);
                    }
                    if (value != 0.0f || target >= MIN_DENSITY) live = live.include(x, y, z);
                }
            }
        }
        Bounds storage = active;
        active = live;
        return pixels == null ? null : new Snapshot(occupancy.origin(), visible.expand(SIDE), storage, pixels, fluxPixels, open);
    }

    private void updateOccupancy(VoxelOccupancy updated) {
        if (updated != occupancy) replaceOccupancy(updated);
    }

    private void replaceOccupancy(VoxelOccupancy updated) {
        BitSet newOpen = updated.updateOpenBlocks(occupancy, open);
        Position origin = updated.origin();
        if (occupancy != null && !active.empty()) {
            Position previous = occupancy.origin();
            int moveX = previous.x() - origin.x();
            int moveY = previous.y() - origin.y();
            int moveZ = previous.z() - origin.z();
            boolean moved = !previous.equals(origin);
            if (moved) {
                next.clear();
                if (shiftedDisplay == null) shiftedDisplay = new DensityBuffer();
                else shiftedDisplay.clear();
            }
            DensityBuffer newDensity = moved ? next : density;
            DensityBuffer newDisplay = moved ? shiftedDisplay : display;
            Bounds retained = Bounds.EMPTY;
            for (int z = active.minZ(); z < active.maxZ(); z++) {
                for (int y = active.minY(); y < active.maxY(); y++) {
                    for (int x = active.minX(); x < active.maxX(); x++) {
                        int px = x + moveX, py = y + moveY, pz = z + moveZ;
                        if (!inside(px, py, pz)) continue;
                        int oldIndex = index(x, y, z);
                        int newIndex = index(px, py, pz);
                        if (!newOpen.get(newIndex)) {
                            newDensity.set(newIndex, 0.0f);
                            newDisplay.set(newIndex, 0.0f);
                            newDensity.setFlux(newIndex, 0.0f);
                            newDisplay.setFlux(newIndex, 0.0f);
                            continue;
                        }
                        float amount = density.get(oldIndex), shown = display.get(oldIndex);
                        if (amount == 0.0f && shown == 0.0f) continue;
                        newDensity.set(newIndex, amount);
                        newDisplay.set(newIndex, shown);
                        newDensity.setFlux(newIndex, density.flux(oldIndex));
                        newDisplay.setFlux(newIndex, display.flux(oldIndex));
                        retained = retained.include(px, py, pz);
                    }
                }
            }
            if (moved) {
                next = density;
                shiftedDisplay = display;
                density = newDensity;
                display = newDisplay;
            }
            active = retained;
        }
        open = newOpen;
        occupancy = updated;
    }

    static int index(int x, int y, int z) {
        return VAPOR.index(x, y, z);
    }

    private static boolean inside(int x, int y, int z) {
        return VAPOR.contains(x, y, z);
    }
}
