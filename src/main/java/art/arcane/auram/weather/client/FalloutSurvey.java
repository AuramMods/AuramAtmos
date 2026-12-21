package art.arcane.auram.weather.client;

import art.arcane.auram.weather.WeatherNetwork;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.Arrays;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.function.BiPredicate;

final class FalloutSurvey {
    private static final int TILE = WeatherNetwork.TILE_SIZE;
    private static final int[] EAST = {1, 1, 0, -1, -1, -1, 0, 1};
    private static final int[] SOUTH = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final int FRESH_SECONDS = 12;
    static final int UNKNOWN = -1;
    static final int DIRECT = 1 << 12;
    static final int DETOUR = 1 << 13;
    static final int MARK = 1 << 14;
    private final Long2ObjectOpenHashMap<Sample> tiles = new Long2ObjectOpenHashMap<>();
    private Destination destination;
    private double lastDistance = Double.POSITIVE_INFINITY;
    private float nextClick;

    private record Destination(int column, int row) {}
    private record Step(int cell, int cost) {}
    private record Sample(int column, int row, byte[] strength, byte[] coverage, float[] motion, float time) {
        int read(int index, float now) {
            if (coverage[index] == 0 || now - time >= FRESH_SECONDS) return UNKNOWN;
            return strength == null ? 0 : strength[index] & 255;
        }
    }

    void reset() {
        tiles.clear();
        destination = null;
        nextClick = 0;
        lastDistance = Double.POSITIVE_INFINITY;
    }

    void retain(BiPredicate<Integer, Integer> overlaps) {
        tiles.values().removeIf(sample -> !overlaps.test(sample.column, sample.row));
    }

    private static long key(int column, int row) {
        return (long) column << 32 | Integer.toUnsignedLong(row);
    }

    void accept(WeatherNetwork.Tile tile, int rank, float now) {
        long key = key(tile.x(), tile.z());
        if (rank < 1 || tile.survey() == null) {
            tiles.remove(key);
            return;
        }
        var current = new Sample(tile.x(), tile.z(), tile.radiation(), tile.survey(), new float[TILE * TILE], now);
        var previous = tiles.get(key);
        if (rank >= 2 && previous != null) {
            for (int index = 0; index < TILE * TILE; index++) {
                int bearing = current.coverage[index] - 2;
                if (bearing < 0 || bearing >= EAST.length) continue;
                int before = previous.read(index, now);
                int after = current.read(index, now);
                if (before < 0 || after <= 0 || after < before) continue;
                int column = tile.x() * TILE + index % TILE;
                int row = tile.z() * TILE + index / TILE;
                int upwind = read(column - EAST[bearing], row - SOUTH[bearing], now);
                if (upwind < 0 || (upwind & 255) <= before) continue;
                if (after > before) current.motion[index] = now + 5;
                else if (current.coverage[index] == previous.coverage[index]) current.motion[index] = previous.motion[index];
            }
        }
        tiles.put(key, current);
    }

    int read(int column, int row, float now) {
        var sample = tiles.get(key(Math.floorDiv(column, TILE), Math.floorDiv(row, TILE)));
        if (sample == null) return UNKNOWN;
        int index = Math.floorMod(row, TILE) * TILE + Math.floorMod(column, TILE);
        int reading = sample.read(index, now);
        if (reading <= 0 || sample.motion[index] <= now) return reading;
        int bearing = sample.coverage[index] - 2;
        return reading | (bearing + 1) << 8;
    }

    boolean warn(double blockX, double blockZ, float now) {
        int centerX = (int) Math.floor(blockX / 16);
        int centerZ = (int) Math.floor(blockZ / 16);
        double nearest = Double.POSITIVE_INFINITY;
        for (int row = centerZ - 2; row <= centerZ + 2; row++) {
            for (int column = centerX - 2; column <= centerX + 2; column++) {
                if (read(column, row, now) <= 0) continue;
                double dx = Math.max(0, Math.abs(blockX - column * 16 - 8) - 8);
                double dz = Math.max(0, Math.abs(blockZ - row * 16 - 8) - 8);
                nearest = Math.min(nearest, Math.hypot(dx, dz));
            }
        }
        boolean approaching = nearest < lastDistance;
        lastDistance = nearest;
        if (!approaching || nearest > 24 || now < nextClick) return false;
        nextClick = now + 0.35f + (float) nearest / 16;
        return true;
    }

    boolean mark(int column, int row) {
        var point = new Destination(column, row);
        destination = point.equals(destination) ? null : point;
        return destination != null;
    }

    enum Route { NONE, MISSING, DIRECT_ONLY, DETOUR_FOUND, PARTIAL }

    Route snapshot(int[] grid, int centerX, int centerZ, int radius, int rank, float now) {
        int side = radius * 2 + 1;
        for (int index = 0; index < grid.length; index++) {
            int reading = rank == 0 ? UNKNOWN : read(centerX - radius + index % side, centerZ - radius + index / side, now);
            grid[index] = rank < 2 && reading > 0 ? reading & 255 : reading;
        }
        if (rank < 3 || destination == null) return Route.NONE;
        int dx = destination.column - centerX;
        int dz = destination.row - centerZ;
        if (Math.abs(dx) > radius || Math.abs(dz) > radius) return Route.MISSING;
        int start = grid.length / 2;
        int end = start + dx + dz * side;
        if (grid[end] == UNKNOWN || grid[start] == UNKNOWN) return Route.MISSING;
        grid[end] |= MARK;
        int width = Math.abs(dx);
        int height = Math.abs(dz);
        int columns = 0;
        int rows = 0;
        int crossing = 0;
        boolean complete = true;
        while (columns < width || rows < height) {
            int nextColumn = (2 * columns + 1) * height;
            int nextRow = (2 * rows + 1) * width;
            if (nextColumn <= nextRow) columns++;
            if (nextRow <= nextColumn) rows++;
            int cell = start + Integer.signum(dx) * columns + Integer.signum(dz) * rows * side;
            if (grid[cell] == UNKNOWN) {
                complete = false;
                continue;
            }
            crossing += grid[cell] & 255;
            grid[cell] |= DIRECT;
        }
        if (complete && crossing == 0) return Route.DIRECT_ONLY;
        var pending = new PriorityQueue<>(Comparator.comparingInt(Step::cost));
        int[] cost = new int[grid.length];
        int[] previous = new int[grid.length];
        Arrays.fill(cost, Integer.MAX_VALUE);
        pending.add(new Step(start, 0));
        cost[start] = 0;
        while (!pending.isEmpty()) {
            var step = pending.remove();
            int cell = step.cell;
            if (step.cost != cost[cell]) continue;
            if (cell == end) {
                int exposure = 0;
                for (int path = end; path != start; path = previous[path]) exposure += grid[path] & 255;
                if (complete && exposure >= crossing) return Route.DIRECT_ONLY;
                for (int path = end; path != start; path = previous[path]) grid[path] |= DETOUR;
                return complete ? Route.DETOUR_FOUND : Route.PARTIAL;
            }
            for (int bearing = 0; bearing < 8; bearing += 2) {
                int column = cell % side + EAST[bearing];
                int row = cell / side + SOUTH[bearing];
                if (column < 0 || column >= side || row < 0 || row >= side) continue;
                int next = row * side + column;
                if (grid[next] == UNKNOWN) continue;
                int total = step.cost + 1 + 16 * (grid[next] & 255);
                if (total >= cost[next]) continue;
                previous[next] = cell;
                cost[next] = total;
                pending.add(new Step(next, total));
            }
        }
        return complete ? Route.DIRECT_ONLY : Route.MISSING;
    }

    static int overlay(int reading, int column, int row, int scale, int base) {
        if (reading == UNKNOWN) {
            return column == row || column + row == scale - 1 ? 0x707c8189 : base;
        }
        int dx = column - scale / 2;
        int dz = row - scale / 2;
        int edge = Math.max(Math.abs(dx), Math.abs(dz));
        if ((reading & MARK) != 0 && edge == scale / 2 - 1) return 0xffffffff;
        if ((reading & DETOUR) != 0 && edge <= scale / 4) return 0xffdfff44;
        if ((reading & DIRECT) != 0 && edge <= scale / 8) return 0xfffcf8ff;
        int bearing = (reading >> 8 & 15) - 1;
        if (bearing >= 0) {
            int along = dx * EAST[bearing] + dz * SOUTH[bearing];
            int across = Math.abs(dx * SOUTH[bearing] - dz * EAST[bearing]);
            if (along == scale / 2 - 1 - across && across <= scale / 4 || across == 0 && Math.abs(along) < scale / 2) {
                return 0xffffffff;
            }
        }
        int intensity = reading & 255;
        if (intensity == 0 || (column + row) % 4 >= 2) return base;
        return 0x2000ff | (230 - intensity * 180 / 255) << 8 | (162 + intensity / 3) << 24;
    }
}
