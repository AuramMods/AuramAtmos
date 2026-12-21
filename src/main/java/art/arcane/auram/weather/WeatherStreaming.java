package art.arcane.auram.weather;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

final class WeatherStreaming {
    private static final AtomicLong WINDOWS = new AtomicLong(System.nanoTime());
    private static final int SIZE = WeatherNetwork.TILE_SIZE;
    private static final int MAX_TILES_EXAMINED = 8;
    private static final int MAX_TILES_SENT = 3;
    private final java.util.Map<UUID, View> views = new java.util.HashMap<>();
    private final HaboobFront haboobFront = new HaboobFront();
    private final StormFlashScheduler flashes = new StormFlashScheduler();

    private record Delivered(WeatherNetwork.Tile tile, long sentAt) {}

    private static final class View {
        private WeatherNetwork.Window window;
        private ServerPlayer observer;
        private long[] tiles;
        private int cursor;
        private final Long2ObjectOpenHashMap<Delivered> delivered = new Long2ObjectOpenHashMap<>();

        private void move(ServerPlayer player, int x, int z, int radius, int interval,
                          ResourceKey<Level> dimension, boolean precipitation, int surveyRank) {
            int minX = Math.floorDiv(x - radius, SIZE);
            int maxX = Math.floorDiv(x + radius, SIZE);
            int minZ = Math.floorDiv(z - radius, SIZE);
            int maxZ = Math.floorDiv(z + radius, SIZE);
            int centerX = Math.floorDiv(x, SIZE);
            int centerZ = Math.floorDiv(z, SIZE);
            var near = Comparator.<Long>comparingInt(key -> Math.max(Math.abs(WeatherSweep.x(key) - centerX),
                    Math.abs(WeatherSweep.z(key) - centerZ)));
            tiles = IntStream.rangeClosed(minZ, maxZ).boxed()
                    .flatMap(row -> IntStream.rangeClosed(minX, maxX).mapToObj(column -> WeatherSweep.key(column, row)))
                    .sorted(near).mapToLong(Long::longValue).toArray();
            boolean reset = observer != player || window == null || surveyRank != window.surveyRank()
                    || Math.abs(x - window.x()) > SIZE * 2 || Math.abs(z - window.z()) > SIZE * 2;
            observer = player;
            if (reset) {
                delivered.clear();
                cursor = 0;
            } else {
                delivered.keySet().removeIf(key -> WeatherSweep.x(key) < minX || WeatherSweep.x(key) > maxX
                        || WeatherSweep.z(key) < minZ || WeatherSweep.z(key) > maxZ);
                cursor %= tiles.length;
            }
            long id = reset ? WINDOWS.incrementAndGet() : window.id();
            window = new WeatherNetwork.Window(id, x, z, radius, interval, dimension, false,
                    precipitation && !dimension.equals(Level.OVERWORLD), surveyRank);
            WeatherNetwork.send(player, window);
        }
    }

    void tick(List<ServerPlayer> players, WeatherSimulation simulation, int radius, int interval, ServerLevel level) {
        var dimension = level.dimension();
        views.keySet().removeIf(id -> players.stream().noneMatch(player -> player.getUUID().equals(id)));
        for (ServerPlayer player : players) {
            if (!WeatherNetwork.supported(player)) {
                continue;
            }
            View view = views.computeIfAbsent(player.getUUID(), ignored -> new View());
            var pos = player.chunkPosition();
            int surveyRank = WeatherNetwork.surveyRank(player);
            if (view.observer != player || view.window == null || view.window.surveyRank() != surveyRank
                    || view.window.x() != pos.x || view.window.z() != pos.z
                    || view.window.radius() != radius || view.window.interval() != interval) {
                view.move(player, pos.x, pos.z, radius, interval, dimension, simulation.mode.precipitation(), surveyRank);
            }
            sendTiles(player, simulation, view);
        }
        flashes.tick(level, simulation, players, radius);
    }

    void reset(List<ServerPlayer> players, ResourceKey<Level> dimension) {
        for (ServerPlayer player : players) {
            if (views.containsKey(player.getUUID())) {
                WeatherNetwork.send(player, new WeatherNetwork.Window(WINDOWS.incrementAndGet(), 0, 0, 0, 0, dimension));
            }
        }
        views.clear();
    }

    private void sendTiles(ServerPlayer player, WeatherSimulation simulation, View view) {
        int sent = 0;
        int count = Math.min(MAX_TILES_EXAMINED, view.tiles.length);
        var flux = simulation.fluxSnapshot().intensity();
        var radiation = simulation.radiationSnapshot();
        boolean hasRadiation = radiation.hasVisualField();
        var snapshot = simulation.snapshot();
        boolean hasFlux = !flux.isEmpty();
        boolean fluxOnly = view.window.fluxOnly();
        boolean dust = view.window.dust();
        long now = System.nanoTime();
        boolean surveying = view.window.surveyRank() > 0 && radiation.current(now, view.window.interval());
        if (fluxOnly && !hasFlux && !hasRadiation && !surveying && view.delivered.isEmpty()) return;
        int[] cells = new int[WeatherNetwork.TILE_CELLS];
        for (int examined = 0; examined < count && sent < MAX_TILES_SENT; examined++) {
            long key = view.tiles[view.cursor];
            view.cursor = (view.cursor + 1) % view.tiles.length;
            int tileX = WeatherSweep.x(key);
            int tileZ = WeatherSweep.z(key);
            int minX = tileX * SIZE;
            int minZ = tileZ * SIZE;
            if (dust) haboobFront.prepare(snapshot, minX, minZ);
            boolean any = false;
            byte[] fluxCells = null;
            byte[] radiationCells = null;
            byte[] surveyCells = null;
            for (int z = 0; z < SIZE; z++) {
                for (int x = 0; x < SIZE; x++) {
                    long chunk = WeatherSweep.key(minX + x, minZ + z);
                    if (surveying) {
                        byte direction = radiation.survey().get(chunk);
                        if (direction != 0) {
                            if (surveyCells == null) surveyCells = new byte[WeatherNetwork.TILE_CELLS];
                            surveyCells[z * SIZE + x] = view.window.surveyRank() >= 2 ? direction : 1;
                        }
                    }
                    if (!fluxOnly) {
                        var cell = snapshot.get(chunk);
                        int value = dust && cell != null ? WeatherCellEncoding.encode(cell, haboobFront.strength(x, z))
                                : WeatherCellEncoding.encode(cell);
                        cells[z * SIZE + x] = value;
                        any |= value != 0;
                    }
                    if (hasFlux) {
                        int intensity = Math.round(255f * flux.get(chunk));
                        if (intensity > 0) {
                            if (fluxCells == null) fluxCells = new byte[WeatherNetwork.TILE_CELLS];
                            fluxCells[z * SIZE + x] = (byte) intensity;
                        }
                    }
                    if (hasRadiation) {
                        int strength = radiation.visual(chunk);
                        if (strength > 0) {
                            if (radiationCells == null) radiationCells = new byte[WeatherNetwork.TILE_CELLS];
                            radiationCells[z * SIZE + x] = (byte) strength;
                        }
                    }
                }
            }
            var last = view.delivered.get(key);
            var previous = last == null ? null : last.tile();
            boolean occupied = any || fluxCells != null || radiationCells != null || surveyCells != null;
            if (previous == null ? !occupied
                    : Arrays.equals(previous.cells(), cells) && Arrays.equals(previous.flux(), fluxCells)
                    && Arrays.equals(previous.radiation(), radiationCells) && Arrays.equals(previous.survey(), surveyCells)
                    && (surveyCells == null || now - last.sentAt() < 4_000_000_000L)) {
                continue;
            }
            var tile = new WeatherNetwork.Tile(view.window.id(), tileX, tileZ, cells, fluxCells, radiationCells, surveyCells);
            WeatherNetwork.send(player, tile);
            if (occupied) view.delivered.put(key, new Delivered(tile, now));
            else view.delivered.remove(key);
            cells = new int[WeatherNetwork.TILE_CELLS];
            sent++;
        }
    }
}
