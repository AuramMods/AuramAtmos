package art.arcane.auram.weather;

import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;

/** Keeps measured chunk readings separate from the interpreted strength that lingers after a reading falls. */
final class WeatherFlux {
    private static final String FIELD = "auram:thaumcraft_flux";
    static final int RADIUS = 8;
    private static final int REGION_SIZE = 64;
    private static final int MAX_CAPTURES = 4096;
    private static final float RETENTION = 0.99f;
    private static final float MIN_VISIBLE = 0.5f / 255f;

    private static final Snapshot EMPTY = new Snapshot(new Long2FloatOpenHashMap(), new Long2FloatOpenHashMap());
    private static final List<Offset> OFFSETS = offsets();

    record Snapshot(Long2FloatOpenHashMap intensity, Long2FloatOpenHashMap airborne) {}

    private record Offset(int x, int z, float distance, float edge) {}

    private static final class Source {
        float intensity;
        float windX;
        float windZ;
    }

    private final ConcurrentHashMap<Long, Float> captures = new ConcurrentHashMap<>();
    private Long2ObjectOpenHashMap<Source> sources = new Long2ObjectOpenHashMap<>();
    private volatile Snapshot visible = EMPTY;
    private boolean dirty = true;
    private boolean decaying;

    void capture(int x, int z, float intensity) {
        captures.put(WeatherSweep.key(x, z), intensity);
    }

    void drain(WeatherRegionStore regions, long deadline) throws IOException {
        var pending = captures.entrySet().iterator();
        for (int i = 0; i < MAX_CAPTURES && pending.hasNext() && System.nanoTime() < deadline; i++) {
            var entry = pending.next();
            long key = entry.getKey();
            float intensity = entry.getValue();
            int x = WeatherSweep.x(key);
            int z = WeatherSweep.z(key);
            var region = regions.region(x, z);
            int slot = WeatherRegionStore.slot(x, z);
            long stored = region.get(FIELD, slot, 0L);
            if (measured(stored) != intensity) {
                region.put(FIELD, slot, pack(intensity, interpreted(stored)), 0L);
                dirty = true;
            }
            captures.remove(key, intensity);
        }
    }

    boolean pending() {
        return !captures.isEmpty();
    }

    void clearVisible() {
        visible = EMPTY;
    }

    Snapshot snapshot() {
        return visible;
    }

    void update(WeatherRegionStore regions, List<WeatherSweep.Center> players, int range, boolean moved,
                LongFunction<WeatherModel.Wind> wind) throws IOException {
        if (moved || dirty || decaying) refreshSources(regions, players, range + RADIUS);
        if (sources.isEmpty()) {
            visible = EMPTY;
            return;
        }

        var intensity = new Long2FloatOpenHashMap();
        var airborne = new Long2FloatOpenHashMap();
        for (var entry : sources.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            var source = entry.getValue();
            var localWind = wind.apply(key);
            float speed = Math.max(1f, (float) Math.hypot(localWind.x(), localWind.z()));
            source.windX += 0.3f * (localWind.x() / speed - source.windX);
            source.windZ += 0.3f * (localWind.z() / speed - source.windZ);
            project(airborne, key, source);
        }

        airborne.keySet().removeIf((long key) -> !WeatherSimulation.inRange(key, players, range));
        intensity.putAll(airborne);
        for (var entry : sources.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            if (WeatherSimulation.inRange(key, players, range)) raise(intensity, key, entry.getValue().intensity);
        }
        visible = new Snapshot(intensity, airborne);
    }

    private void refreshSources(WeatherRegionStore regions, List<WeatherSweep.Center> players, int haloRange)
            throws IOException {
        dirty = true;
        var search = new LongOpenHashSet();
        for (var player : players) {
            int startX = Math.floorDiv(player.x() - haloRange, REGION_SIZE) * REGION_SIZE;
            int startZ = Math.floorDiv(player.z() - haloRange, REGION_SIZE) * REGION_SIZE;
            for (int z = startZ; z <= player.z() + haloRange; z += REGION_SIZE) {
                for (int x = startX; x <= player.x() + haloRange; x += REGION_SIZE) {
                    search.add(WeatherSweep.key(x, z));
                }
            }
        }

        var next = new Long2ObjectOpenHashMap<Source>();
        boolean stillDecaying = false;
        for (var it = search.iterator(); it.hasNext();) {
            long key = it.nextLong();
            int regionX = WeatherSweep.x(key);
            int regionZ = WeatherSweep.z(key);
            var region = regions.region(regionX, regionZ);
            var occupied = region.occupied(FIELD);
            for (int slot = occupied.nextSetBit(0); slot >= 0; slot = occupied.nextSetBit(slot + 1)) {
                int x = regionX + slot % REGION_SIZE;
                int z = regionZ + slot / REGION_SIZE;
                long keyInRegion = WeatherSweep.key(x, z);
                if (!WeatherSimulation.inRange(keyInRegion, players, haloRange)) continue;
                long stored = region.get(FIELD, slot, 0L);
                float reported = measured(stored);
                float intensity = Math.max(reported, interpreted(stored) * RETENTION);
                if (intensity < MIN_VISIBLE) intensity = reported;
                if (intensity != interpreted(stored)) {
                    region.put(FIELD, slot, pack(reported, intensity), 0L);
                }
                stillDecaying |= intensity > reported;
                if (intensity >= MIN_VISIBLE) {
                    var source = sources.get(keyInRegion);
                    if (source == null) source = new Source();
                    source.intensity = intensity;
                    next.put(keyInRegion, source);
                }
            }
        }
        sources = next;
        decaying = stillDecaying;
        dirty = false;
    }

    private static void project(Long2FloatOpenHashMap target, long key, Source source) {
        int x = WeatherSweep.x(key);
        int z = WeatherSweep.z(key);
        for (var offset : OFFSETS) {
            // Wind stretches the gradient downwind and compresses it upwind.
            float travel = (offset.x * source.windX + offset.z * source.windZ) / RADIUS;
            float distance = Math.min(1f, offset.distance - 0.65f * travel);
            float strength = source.intensity * offset.edge * (1f - smoothstep(distance));
            raise(target, WeatherSweep.key(x + offset.x, z + offset.z), strength);
        }
    }

    private static void raise(Long2FloatOpenHashMap target, long key, float strength) {
        if (strength >= MIN_VISIBLE && strength > target.get(key)) target.put(key, strength);
    }

    private static List<Offset> offsets() {
        var offsets = new ArrayList<Offset>();
        for (int z = -RADIUS; z <= RADIUS; z++) {
            for (int x = -RADIUS; x <= RADIUS; x++) {
                float distance = (float) Math.hypot(x, z) / RADIUS;
                if (distance <= 0f || distance >= 1f) continue;
                // The last two chunks fade to zero even in a strong tailwind.
                float edge = 1f - smoothstep(Math.max(0f, (distance - 0.75f) * 4f));
                offsets.add(new Offset(x, z, distance, edge));
            }
        }
        return List.copyOf(offsets);
    }

    private static float smoothstep(float t) {
        return t * t * (3f - 2f * t);
    }

    // Older saves contain only the measured float in the low word.
    private static long pack(float measured, float interpreted) {
        return (long) Float.floatToIntBits(interpreted) << 32
                | Integer.toUnsignedLong(Float.floatToIntBits(measured));
    }

    private static float measured(long stored) {
        return Float.intBitsToFloat((int) stored);
    }

    private static float interpreted(long stored) {
        return Float.intBitsToFloat((int) (stored >>> 32));
    }

}
