package art.arcane.auram.weather;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;

import static art.arcane.auram.weather.WeatherNetwork.TILE_SIZE;

/** Tapers the displayed dust across neighboring chunks without feeding it back into the simulation. */
final class HaboobFront {
    private static final int[] WEIGHTS = {1, 6, 15, 20, 15, 6, 1};
    private static final int RADIUS = WEIGHTS.length / 2;
    private static final int PADDED_SIZE = TILE_SIZE + 2 * RADIUS;

    private final float[] row = new float[PADDED_SIZE];
    private final float[] horizontal = new float[PADDED_SIZE * TILE_SIZE];
    private final int[] coverage = new int[PADDED_SIZE * TILE_SIZE];

    static float[] sample(Long2ObjectMap<WeatherSimulation.Cell> snapshot, int chunkX, int chunkZ) {
        var center = snapshot.get(WeatherSweep.key(chunkX, chunkZ));
        if (center == null) return null;
        float sum = 0;
        int weight = 0;
        for (int row = 0; row < WEIGHTS.length; row++) {
            float across = 0;
            int columns = 0;
            for (int column = 0; column < WEIGHTS.length; column++) {
                var neighbor = snapshot.get(WeatherSweep.key(chunkX + column - RADIUS, chunkZ + row - RADIUS));
                if (neighbor == null) continue;
                across += neighbor.haboob() * WEIGHTS[column];
                columns += WEIGHTS[column];
            }
            sum += across * WEIGHTS[row];
            weight += columns * WEIGHTS[row];
        }
        int packed = WeatherCellEncoding.encode(center, sum / weight);
        return new float[]{WeatherCellEncoding.haboob(packed), WeatherCellEncoding.windX(packed), WeatherCellEncoding.windZ(packed)};
    }

    void prepare(Long2ObjectMap<WeatherSimulation.Cell> snapshot, int minX, int minZ) {
        // Read the halo from the same world snapshot, including across packet tile boundaries.
        for (int z = 0; z < PADDED_SIZE; z++) {
            int chunkZ = minZ + z - RADIUS;
            for (int x = 0; x < PADDED_SIZE; x++) {
                var cell = snapshot.get(WeatherSweep.key(minX + x - RADIUS, chunkZ));
                row[x] = cell == null ? -1f : cell.haboob();
            }
            for (int x = 0; x < TILE_SIZE; x++) {
                float sum = 0;
                int weight = 0;
                for (int i = 0; i < WEIGHTS.length; i++) {
                    float strength = row[x + i];
                    if (strength >= 0) {
                        sum += strength * WEIGHTS[i];
                        weight += WEIGHTS[i];
                    }
                }
                int slot = z * TILE_SIZE + x;
                horizontal[slot] = sum;
                coverage[slot] = weight;
            }
        }
    }

    float strength(int x, int z) {
        float sum = 0;
        int weight = 0;
        for (int i = 0; i < WEIGHTS.length; i++) {
            int slot = (z + i) * TILE_SIZE + x;
            sum += horizontal[slot] * WEIGHTS[i];
            weight += coverage[slot] * WEIGHTS[i];
        }
        // Unknown chunks don't count as clear air. The shader tapers the weather window separately.
        return weight == 0 ? 0 : sum / weight;
    }
}
