package art.arcane.auram.weather;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;

/** Transports native NuclearCraft readings without making transported radiation a new source. */
final class WeatherRadiation {
    static final int RADIUS = 8;
    private static final double MIN_RATE = 1e-12;
    private static final double RETENTION = 0.96;
    private static final double TRANSPORT_FRACTION = 0.35;
    private static final Snapshot EMPTY = new Snapshot(new Long2DoubleOpenHashMap(), new Long2DoubleOpenHashMap(),
            Double.POSITIVE_INFINITY, new Long2ByteOpenHashMap(), 0, Map.of());
    private static final List<Offset> OFFSETS = offsets();

    private final ConcurrentHashMap<Long, Reading> pending = new ConcurrentHashMap<>();
    private final Long2ObjectOpenHashMap<Source> sources = new Long2ObjectOpenHashMap<>();
    private final Long2LongOpenHashMap measured = new Long2LongOpenHashMap();
    private final LongSupplier clock;
    private volatile Snapshot visible = EMPTY;
    private volatile Map<Long, Double> filters = Map.of();

    WeatherRadiation() {
        this(System::nanoTime);
    }

    WeatherRadiation(LongSupplier clock) {
        this.clock = clock;
    }

    private record Reading(double rate, boolean loaded, long time) {}
    private record Offset(int x, int z, double taper) {}

    private static final class Source {
        Reading reading;
        double plume;
        float driftX;
        float driftZ;
    }

    record Snapshot(Long2DoubleOpenHashMap rates, Long2DoubleOpenHashMap nativeRates, double harmfulRate,
                    Long2ByteOpenHashMap survey, long captured, Map<Long, Double> filters) {
        double rate(long key) {
            return filtered(rates.get(key), key, filters);
        }

        boolean hasVisualField() {
            return Double.isFinite(harmfulRate) && (!rates.isEmpty() || !nativeRates.isEmpty());
        }

        int visual(long key) {
            double relative = Math.max(rate(key), nativeRates.get(key)) / harmfulRate;
            if (relative <= 1.0) return 0;
            return (int) Math.min(255, Math.ceil(255 * Math.log(relative) / Math.log(128)));
        }

        boolean current(long now, int intervalMillis) {
            return !survey.isEmpty() && now - captured <= Math.max(5_000L, 3L * intervalMillis) * 1_000_000L;
        }
    }

    private static double filtered(double rate, long key, Map<Long, Double> filters) {
        return rate == 0 || filters.isEmpty() ? rate : rate * (1 - filters.getOrDefault(key, 0.0));
    }

    void filters(Map<Long, Double> removal) {
        filters = Map.copyOf(removal);
    }

    double exposure(long key) {
        return filtered(visible.rates.get(key), key, filters);
    }

    void capture(int x, int z, double rate, boolean loaded) {
        pending.put(WeatherSweep.key(x, z), new Reading(Double.isFinite(rate) && rate >= MIN_RATE ? rate : 0,
                loaded, clock.getAsLong()));
    }

    Snapshot snapshot() {
        return visible;
    }

    void pause() {
        visible = EMPTY;
        drain();
    }

    private void drain() {
        pending.forEach((key, reading) -> {
            if (pending.remove(key, reading)) {
                if (reading.loaded) measured.put(key.longValue(), reading.time);
                else measured.remove(key.longValue());
                Source source = reading.rate > 0 ? sources.computeIfAbsent(key.longValue(), ignored -> new Source())
                        : sources.get(key.longValue());
                if (source != null) source.reading = reading;
            }
        });
    }

    void update(List<WeatherSweep.Center> players, int range, double harmfulRate, LongFunction<WeatherModel.Wind> wind) {
        drain();
        if (harmfulRate == 0) {
            visible = EMPTY;
            return;
        }
        if (sources.isEmpty() && measured.isEmpty()) {
            visible = EMPTY;
            return;
        }

        var next = new Long2DoubleOpenHashMap();
        var nativeRates = new Long2DoubleOpenHashMap();
        var entries = sources.long2ObjectEntrySet().fastIterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            long key = entry.getLongKey();
            Source source = entry.getValue();
            Reading reading = source.reading;
            double nativeRate = reading.rate;
            if (!reading.loaded) {
                // An unloaded chunk no longer refreshes the airborne field.
                nativeRate *= RETENTION;
                source.reading = new Reading(nativeRate, false, reading.time);
            }
            source.plume = Math.max(nativeRate, source.plume * RETENTION);
            if (source.plume < MIN_RATE) {
                entries.remove();
                continue;
            }
            if (!WeatherSimulation.inRange(key, players, range + RADIUS)) continue;

            var cellWind = wind.apply(key);
            float fading = (float) (1 - nativeRate / source.plume);
            float drift = 3f + 2.5f * fading;
            source.driftX += 0.20f * (cellWind.x() * drift - source.driftX);
            source.driftZ += 0.20f * (cellWind.z() * drift - source.driftZ);
            double width = 2.8 + 1.4 * fading;
            project(next, key, source, width);
            if (WeatherSimulation.inRange(key, players, range)) raise(nativeRates, key, nativeRate);
        }
        next.keySet().removeIf((long key) -> !WeatherSimulation.inRange(key, players, range));
        long now = clock.getAsLong();
        var survey = new Long2ByteOpenHashMap(measured.size());
        var applied = filters;
        if (Double.isFinite(harmfulRate)) {
            var chunks = measured.long2LongEntrySet().fastIterator();
            while (chunks.hasNext()) {
                var sample = chunks.next();
                if (now - sample.getLongValue() >= 30_000_000_000L) {
                    chunks.remove();
                    continue;
                }
                long chunk = sample.getLongKey();
                if (!WeatherSimulation.inRange(chunk, players, range)) continue;
                byte direction = 1;
                if (Math.max(filtered(next.get(chunk), chunk, applied), nativeRates.get(chunk)) > harmfulRate) {
                    var localWind = wind.apply(chunk);
                    if (Math.hypot(localWind.x(), localWind.z()) >= 0.1) {
                        direction = (byte) (2 + Math.floorMod(Math.round(Math.atan2(localWind.z(), localWind.x()) * 4 / Math.PI), 8));
                    }
                }
                survey.put(chunk, direction);
            }
        }
        visible = new Snapshot(next, nativeRates, harmfulRate, survey, now, applied);
    }

    private static void project(Long2DoubleOpenHashMap target, long key, Source source, double width) {
        int x = WeatherSweep.x(key);
        int z = WeatherSweep.z(key);
        double inverseWidthSquared = 1 / (width * width);
        double amount = TRANSPORT_FRACTION * source.plume;
        for (var offset : OFFSETS) {
            double dx = offset.x - source.driftX;
            double dz = offset.z - source.driftZ;
            double shape = 1 + (dx * dx + dz * dz) * inverseWidthSquared;
            double rate = amount * offset.taper / (shape * shape);
            raise(target, WeatherSweep.key(x + offset.x, z + offset.z), rate);
        }
    }

    private static void raise(Long2DoubleOpenHashMap target, long key, double rate) {
        if (rate >= MIN_RATE && rate > target.get(key)) target.put(key, rate);
    }

    private static List<Offset> offsets() {
        var offsets = new ArrayList<Offset>();
        for (int z = -RADIUS; z <= RADIUS; z++) {
            for (int x = -RADIUS; x <= RADIUS; x++) {
                double edge = 1 - (x * x + z * z) / (double) (RADIUS * RADIUS);
                if (edge > 0) offsets.add(new Offset(x, z, edge * edge));
            }
        }
        return List.copyOf(offsets);
    }
}
