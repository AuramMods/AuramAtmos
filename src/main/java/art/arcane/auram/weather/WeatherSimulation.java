package art.arcane.auram.weather;

import art.arcane.auram.field.PortalFieldNetwork.WeatherFrame;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongFunction;

final class WeatherSimulation implements AutoCloseable {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String HUMIDITY = "auram:humidity";
    private static final String PRESSURE = "auram:pressure";
    private static final String WIND_X = "auram:wind_x";
    private static final String WIND_Z = "auram:wind_z";
    private static final String PRECIPITATION = "auram:precipitation";
    private static final String HABOOB = "auram:haboob";
    private static final String UPDATED = "auram:updated";
    private static final long FLUSH_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long IDLE_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private static final int MAX_CAPTURES_PER_PASS = 4096;
    enum Mode {
        OVERWORLD, TWILIGHT, GLACIO, ATUM(1.0), MARS(0.5), VENUS(0.25), MERCURY(0.5), FLUX_ONLY;

        final double dustScale;

        Mode() { this(0.0); }

        Mode(double dustScale) { this.dustScale = dustScale; }

        boolean precipitation() {
            return dustScale == 0 && this != FLUX_ONLY;
        }
    }

    record Input(List<WeatherSweep.Center> players, long dayTime, long gameTime,
                 int radius, int intervalMillis, double chase, boolean enabled,
                 List<WeatherAnomaly> anomalies, WeatherSpeed speed, double harmfulRadiationRate,
                 List<WeatherSweep.Center> portals) {
        Input(List<WeatherSweep.Center> players, long dayTime, long gameTime, int radius, int intervalMillis,
              double chase, boolean enabled, List<WeatherAnomaly> anomalies, WeatherSpeed speed) {
            this(players, dayTime, gameTime, radius, intervalMillis, chase, enabled, anomalies, speed, 0, List.of());
        }

        Input(List<WeatherSweep.Center> players, long dayTime, long gameTime, int radius, int intervalMillis,
              double chase, boolean enabled, List<WeatherAnomaly> anomalies, WeatherSpeed speed, double harmfulRadiationRate) {
            this(players, dayTime, gameTime, radius, intervalMillis, chase, enabled, anomalies, speed, harmfulRadiationRate, List.of());
        }
    }
    record Cell(WeatherModel.Sample sample, float precipitation, long updated, boolean snow, float haboob) {
        Cell(WeatherModel.Sample sample, float precipitation, long updated, boolean snow) {
            this(sample, precipitation, updated, snow, 0f);
        }
    }

    record Stats(double passMillis, int intervalMillis, float multiplier, int requested, int eligible, int refreshed,
                 long oldestMillis) {
        String debugValue() {
            var line = new StringBuilder(String.format(Locale.ROOT, "%.1f/%d ms", passMillis, intervalMillis));
            if (multiplier != 1) line.append(" | ").append(multiplier).append('x');
            if (refreshed < eligible) line.append(" | updated ").append(refreshed).append('/').append(eligible);
            if (eligible < requested) line.append(" | climate ").append(eligible).append('/').append(requested);
            if (oldestMillis >= intervalMillis) {
                line.append(String.format(Locale.ROOT, " | oldest %.1f s", oldestMillis / 1000.0));
            }
            return line.toString();
        }
    }

    private final WeatherRegionStore regions;
    private final WeatherModel model;
    private final boolean dust;
    final Mode mode;
    private final WeatherFlux flux = new WeatherFlux();
    private final WeatherRadiation radiation = new WeatherRadiation();
    private final VoxyWeatherBaseline voxy;
    private int voxyCursor;
    private final Thread worker;
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private final ConcurrentLinkedQueue<Runnable> fieldRequests = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<Long, WeatherClimate> captures = new ConcurrentHashMap<>();
    private volatile Long2ObjectOpenHashMap<Cell> visible = new Long2ObjectOpenHashMap<>();
    private volatile Input input;
    private volatile Stats stats;
    private volatile boolean stopping;
    private List<WeatherSweep.Center> previousPlayers = List.of();
    private List<WeatherSweep.Center> previousPortals = List.of();
    private int previousRadius;
    private WeatherSweep.Coverage coverage = WeatherSweep.coverage(List.of(), 0);
    private long nextErrorLog;
    private boolean captureIoFailed;

    WeatherSimulation(Path directory, long seed, VoxyWeatherBaseline voxy) {
        this(directory, seed, voxy, Mode.OVERWORLD);
    }

    WeatherSimulation(Path directory, long seed, VoxyWeatherBaseline voxy, Mode mode) {
        this.voxy = voxy;
        this.dust = mode.dustScale > 0.0;
        this.mode = mode;
        regions = new WeatherRegionStore(directory, 144);
        model = new WeatherModel(seed, mode == Mode.TWILIGHT, dust ? mode.dustScale : 1.0);
        worker = new Thread(this::run, "Auram weather " + directory.getFileName());
        worker.start();
    }

    void input(Input frame) {
        Input previous = input;
        input = frame;
        if (previous == null || previous.enabled != frame.enabled || previous.intervalMillis != frame.intervalMillis
                || previous.speed != frame.speed) {
            signalWorker();
        }
    }

    boolean pause() {
        if (input == null) return false;
        input = null;
        signalWorker();
        return true;
    }

    void capture(int x, int z, WeatherClimate climate) {
        if (captures.putIfAbsent(WeatherSweep.key(x, z), climate) == null) signalPausedWorker();
    }

    void captureFlux(int x, int z, float intensity) {
        flux.capture(x, z, intensity);
        signalPausedWorker();
    }

    WeatherFlux.Snapshot fluxSnapshot() {
        return flux.snapshot();
    }

    void captureRadiation(int x, int z, double rate, boolean loaded) {
        radiation.capture(x, z, rate, loaded);
        signalPausedWorker();
    }

    private void signalPausedWorker() {
        Input frame = input;
        if (frame == null || !frame.enabled) signalWorker();
    }

    private void signalWorker() {
        if (wakePending.compareAndSet(false, true)) LockSupport.unpark(worker);
    }

    WeatherRadiation.Snapshot radiationSnapshot() {
        return radiation.snapshot();
    }

    void airFilters(Map<Long, Double> removal) {
        radiation.filters(removal);
    }

    double exposure(long key) {
        return radiation.exposure(key);
    }

    @FunctionalInterface
    private interface FieldOperation<T> {
        T run(WeatherRegionStore.Region region, int slot);
    }

    synchronized CompletableFuture<Float> readField(String field, int x, int z, float resting) {
        return request(x, z, (region, slot) -> region.getFloat(field, slot, resting));
    }

    synchronized CompletableFuture<Void> writeField(String field, int x, int z, float value, float resting) {
        return request(x, z, (region, slot) -> {
            region.putFloat(field, slot, value, resting);
            return null;
        });
    }

    private <T> CompletableFuture<T> request(int x, int z, FieldOperation<T> action) {
        if (stopping) {
            return CompletableFuture.failedFuture(new IllegalStateException("Weather storage is closing"));
        }
        var result = new CompletableFuture<T>();
        fieldRequests.add(() -> {
            try {
                result.complete(action.run(regions.region(x, z), WeatherRegionStore.slot(x, z)));
            } catch (IOException | RuntimeException ex) {
                result.completeExceptionally(ex);
            }
        });
        signalWorker();
        return result;
    }

    Cell cell(int chunkX, int chunkZ) {
        return visible.get(WeatherSweep.key(chunkX, chunkZ));
    }

    // A published map is never modified by the weather worker.
    Long2ObjectMap<Cell> snapshot() {
        return visible;
    }

    float windPower(int chunkX, int chunkZ, long gameTime, WeatherSpeed speed) {
        if (mode == Mode.FLUX_ONLY) return WindPower.UNAVAILABLE;
        var wind = windAt(chunkX, chunkZ, gameTime, speed);
        return WindPower.multiplier(wind.x(), wind.z());
    }

    WeatherModel.Wind windAt(int chunkX, int chunkZ, long gameTime, WeatherSpeed speed) {
        Cell cell = cell(chunkX, chunkZ);
        if (cell != null) {
            var sample = cell.sample();
            return new WeatherModel.Wind(sample.windX(), sample.windZ());
        }

        // Loaded machines outside player coverage can use the same deterministic wind target.
        // This path reads no terrain or persisted weather fields on the server thread.
        var wind = model.wind(chunkX + 0.5, chunkZ + 0.5, speed.weatherSeconds(gameTime, System.nanoTime()));
        float x = wind.x();
        float z = wind.z();
        Input frame = input;
        if (frame != null) {
            for (var anomaly : frame.anomalies()) {
                float weight = anomaly.weight(chunkX, chunkZ, gameTime);
                x += weight * anomaly.windX();
                z += weight * anomaly.windZ();
            }
        }
        return new WeatherModel.Wind(x, z);
    }

    Stats stats() {
        return stats;
    }

    private void run() {
        long lastPass = 0;
        long nextFlush = System.nanoTime() + FLUSH_NANOS;
        try (regions; voxy) {
            while (!stopping) {
                // Producers publish before signalling. A signal during this pass prevents a stale wait.
                wakePending.set(false);
                Input frame = input;
                long start = System.nanoTime();
                long nextPass = 0;
                if (frame != null && frame.enabled) {
                    int intervalMillis = frame.speed.intervalMillis(frame.intervalMillis, start);
                    long interval = TimeUnit.MILLISECONDS.toNanos(intervalMillis);
                    nextPass = lastPass == 0 ? start : lastPass + interval;
                    if (start - nextPass >= 0) {
                        pass(frame, start, start + interval, intervalMillis);
                        lastPass = start;
                        nextPass = start + interval;
                    }
                } else {
                    captureIoFailed = false;
                    if (!visible.isEmpty()) visible = new Long2ObjectOpenHashMap<>();
                    flux.clearVisible();
                    radiation.pause();
                    drainFlux(System.nanoTime() + IDLE_NANOS);
                    stats = null;
                    lastPass = 0;
                    drainCaptures(System.nanoTime() + IDLE_NANOS);
                }
                drainFieldRequests(32);
                if (System.nanoTime() >= nextFlush) {
                    try {
                        regions.flush();
                    } catch (IOException ex) {
                        logIoFailure(ex);
                    }
                    nextFlush = System.nanoTime() + FLUSH_NANOS;
                }
                long remaining = System.nanoTime();
                long wait = nextPass == 0 ? nextFlush - remaining : Math.min(nextPass - remaining, IDLE_NANOS);
                if (nextPass == 0 && (!captures.isEmpty() || flux.pending())) {
                    if (!captureIoFailed) continue;
                    wait = Math.min(wait, IDLE_NANOS);
                }
                if (!stopping && fieldRequests.isEmpty() && !wakePending.get()) {
                    LockSupport.parkNanos(this, Math.max(1, wait));
                }
            }
            drainFieldRequests(Integer.MAX_VALUE);
            while (flux.pending()) {
                try {
                    flux.drain(regions, Long.MAX_VALUE);
                } catch (IOException ex) {
                    logIoFailure(ex);
                    break;
                }
            }
            while (!captures.isEmpty() && drainCaptures(Long.MAX_VALUE) > 0) {
                // Preserve already captured terrain even if shutdown occurs before the next weather pass.
            }
        } catch (IOException ex) {
            LOGGER.error("Could not close Auram weather storage", ex);
        }
    }

    private void drainFieldRequests(int limit) {
        for (int i = 0; i < limit; i++) {
            Runnable request = fieldRequests.poll();
            if (request == null) {
                break;
            }
            request.run();
        }
    }

    private void pass(Input frame, long started, long deadline, int intervalMillis) {
        if (mode != Mode.FLUX_ONLY) drainCaptures(Math.min(deadline, started + TimeUnit.MILLISECONDS.toNanos(12)));
        boolean moved = frame.radius != previousRadius || !frame.players.equals(previousPlayers);
        drainFlux(Math.min(deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(12)));
        double weatherSeconds = frame.speed.weatherSeconds(frame.gameTime, started);
        LongFunction<WeatherModel.Wind> windAt = key -> {
            int x = WeatherSweep.x(key);
            int z = WeatherSweep.z(key);
            Cell cell = visible.get(key);
            if (cell != null) return new WeatherModel.Wind(cell.sample.windX(), cell.sample.windZ());
            var wind = model.wind(x + 0.5, z + 0.5, weatherSeconds);
            float windX = wind.x();
            float windZ = wind.z();
            for (var anomaly : frame.anomalies) {
                float weight = anomaly.weight(x, z, frame.gameTime);
                windX += weight * anomaly.windX();
                windZ += weight * anomaly.windZ();
            }
            return new WeatherModel.Wind(Math.max(-1, Math.min(1, windX)), Math.max(-1, Math.min(1, windZ)));
        };
        try {
            flux.update(regions, frame.players, frame.radius, moved, windAt);
        } catch (IOException ex) {
            logIoFailure(ex);
        }
        radiation.update(frame.players, frame.radius, frame.harmfulRadiationRate, windAt);
        if (mode == Mode.FLUX_ONLY) {
            previousPlayers = frame.players;
            previousRadius = frame.radius;
            return;
        }

        // Published snapshots are read-only. A separate map keeps propagation independent of sweep order.
        var next = visible.clone();
        if (moved || !frame.portals.equals(previousPortals)) {
            int portalRadius = frame.portals.isEmpty() ? 0
                    : Math.min(frame.radius, WeatherFrame.RADIUS);
            coverage = WeatherSweep.coverage(frame.players, frame.radius, frame.portals, portalRadius);
            next.keySet().removeIf((long key) -> !inRange(key, frame.players, frame.radius)
                    && !inRange(key, frame.portals, portalRadius));
            previousPlayers = frame.players;
            previousPortals = frame.portals;
            previousRadius = frame.radius;
            voxyCursor = 0;
        }

        // Each pass still advances one configured interval of cell chasing and wind transport.
        float alpha = WeatherModel.alpha(frame.chase, frame.intervalMillis);
        var transport = WeatherModel.Transport.forPass(frame.chase, frame.intervalMillis);
        if (dust) {
            // Dry fronts drift across the dunes without using rain's faster air mass transport.
            transport = new WeatherModel.Transport(transport.reach() * 0.25f,
                    transport.relaxation(), transport.diffusion());
        }
        WeatherModel.Snapshot previous = this::previousSample;
        long now = System.currentTimeMillis();
        int refreshed = 0;
        for (var cells = coverage.order().iterator(); cells.hasNext();) {
            long key = cells.nextLong();
            if (stopping || System.nanoTime() >= deadline) {
                break;
            }
            try {
                if (update(next, key, frame, alpha, transport, previous, weatherSeconds, now)) {
                    refreshed++;
                }
            } catch (IOException ex) {
                logIoFailure(ex);
            }
        }
        visible = next;
        backfillVoxy(deadline);
        int eligible = 0;
        long oldest = Long.MAX_VALUE;
        for (var entry : coverage.regions().long2ObjectEntrySet()) {
            if (stopping) {
                return;
            }
            try {
                long regionKey = entry.getLongKey();
                var region = regions.region(WeatherSweep.x(regionKey), WeatherSweep.z(regionKey));
                var counts = region.coverage(entry.getValue(), dust ? UPDATED : WeatherClimate.FIRST_SAMPLE, UPDATED);
                eligible += counts.eligible();
                oldest = Math.min(oldest, counts.earliestUpdate());
            } catch (IOException ex) {
                logIoFailure(ex);
            }
        }
        double elapsed = (System.nanoTime() - started) / 1_000_000.0;
        stats = new Stats(elapsed, intervalMillis, frame.speed.multiplier(started), coverage.order().size(),
                eligible, refreshed,
                oldest == Long.MAX_VALUE ? -1 : Math.max(0, now - oldest));
    }

    private boolean update(Long2ObjectOpenHashMap<Cell> next, long key, Input frame, float alpha,
                           WeatherModel.Transport transport, WeatherModel.Snapshot previous,
                           double weatherSeconds, long now)
            throws IOException {
        int x = WeatherSweep.x(key);
        int z = WeatherSweep.z(key);
        WeatherRegionStore.Region region = regions.region(x, z);
        int slot = WeatherRegionStore.slot(x, z);
        WeatherClimate climate = dust ? null : WeatherClimate.load(region, slot);
        if (!dust && climate == null) {
            return false;
        }

        var localClimate = dust ? null : climate.average();
        WeatherModel.Sample target = dust ? model.drySample(x, z, weatherSeconds)
                : model.sample(x, z, frame.dayTime, weatherSeconds, localClimate);
        float humidity = 0;
        float pressure = 0;
        float windX = 0;
        float windZ = 0;
        for (WeatherAnomaly anomaly : frame.anomalies) {
            float weight = anomaly.weight(x, z, frame.gameTime);
            if (weight > 0) {
                if (!dust) humidity += weight * anomaly.humidity();
                pressure += weight * anomaly.pressure();
                windX += weight * anomaly.windX();
                windZ += weight * anomaly.windZ();
            }
        }
        boolean forced = humidity != 0 || pressure != 0 || windX != 0 || windZ != 0;
        if (forced) {
            target = target.withAnomaly(humidity, pressure, windX, windZ);
        }
        long last = region.get(UPDATED, slot, 0);
        WeatherModel.Sample value = last == 0 ? target : new WeatherModel.Sample(
                dust ? 0f : region.getFloat(HUMIDITY, slot, 0), region.getFloat(PRESSURE, slot, 0.5f),
                region.getFloat(WIND_X, slot, 0), region.getFloat(WIND_Z, slot, 0)).chase(target, alpha);
        WeatherModel.Sample transported = model.transport(value, target, x, z, weatherSeconds, transport, previous);
        value = forced ? transported.retainForcing(value, humidity, pressure, windX, windZ) : transported;
        float precipitation = dust ? 0f : model.precipitation(value);
        float haboob = dust ? WeatherModel.haboob(value) : 0f;
        if (!dust) region.putFloat(HUMIDITY, slot, value.humidity(), 0);
        region.putFloat(PRESSURE, slot, value.pressure(), 0.5f);
        region.putFloat(WIND_X, slot, value.windX(), 0);
        region.putFloat(WIND_Z, slot, value.windZ(), 0);
        if (dust) region.putFloat(HABOOB, slot, haboob, 0);
        else region.putFloat(PRECIPITATION, slot, precipitation, 0);
        region.put(UPDATED, slot, now, 0);
        boolean snow = !dust && (mode == Mode.GLACIO || localClimate.warm() < 0.15f);
        next.put(key, new Cell(value, precipitation, now, snow, haboob));
        return true;
    }

    private WeatherModel.Sample previousSample(int x, int z) {
        Cell cell = cell(x, z);
        return cell == null ? null : cell.sample;
    }

    private void backfillVoxy(long deadline) {
        if (voxy == null || coverage.order().isEmpty() || System.nanoTime() >= deadline) {
            return;
        }
        try {
            if (!voxy.ready()) {
                return;
            }
            long stop = Math.min(deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(12));
            for (int examined = 0; examined < 96 && System.nanoTime() < stop; examined++) {
                long key = coverage.order().getLong(voxyCursor);
                voxyCursor = (voxyCursor + 1) % coverage.order().size();
                int x = WeatherSweep.x(key);
                int z = WeatherSweep.z(key);
                var region = regions.region(x, z);
                int slot = WeatherRegionStore.slot(x, z);
                if (!WeatherClimate.hasSurfaceData(region.get(WeatherClimate.FIRST_SAMPLE, slot, 0))) {
                    WeatherClimate climate = voxy.readColumn(x, z);
                    if (climate != null) {
                        climate.save(region, slot);
                    }
                }
            }
        } catch (IOException ex) {
            logIoFailure(ex);
        }
    }

    private int drainCaptures(long deadline) {
        int count = 0;
        var pending = captures.entrySet().iterator();
        while (count < MAX_CAPTURES_PER_PASS && pending.hasNext() && System.nanoTime() < deadline) {
            var entry = pending.next();
            int x = WeatherSweep.x(entry.getKey());
            int z = WeatherSweep.z(entry.getKey());
            try {
                var region = regions.region(x, z);
                int slot = WeatherRegionStore.slot(x, z);
                entry.getValue().save(region, slot);
                captures.remove(entry.getKey(), entry.getValue());
                count++;
            } catch (IOException ex) {
                captureIoFailed = true;
                logIoFailure(ex);
            }
        }
        return count;
    }

    private void drainFlux(long deadline) {
        try {
            flux.drain(regions, deadline);
        } catch (IOException ex) {
            captureIoFailed = true;
            logIoFailure(ex);
        }
    }

    static boolean inRange(long key, List<WeatherSweep.Center> players, int radius) {
        int x = WeatherSweep.x(key);
        int z = WeatherSweep.z(key);
        for (WeatherSweep.Center center : players) {
            if (Math.abs(center.x() - x) <= radius && Math.abs(center.z() - z) <= radius) {
                return true;
            }
        }
        return false;
    }

    private void logIoFailure(IOException ex) {
        long now = System.nanoTime();
        if (now >= nextErrorLog) {
            LOGGER.warn("Auram weather region I/O failed", ex);
            nextErrorLog = now + FLUSH_NANOS;
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            stopping = true;
        }
        signalWorker();
        try {
            worker.join();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
