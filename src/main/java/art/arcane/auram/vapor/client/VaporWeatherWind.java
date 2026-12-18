package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.weather.client.WeatherClient;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.levelgen.Heightmap;

import static art.arcane.auram.field.VoxelGrid.SECTION;
import static art.arcane.auram.field.VoxelGrid.VAPOR;

/** A tick snapshot of the chunk-center weather vectors and the columns that can receive them. */
record VaporWeatherWind(Roof roof, float[] vectors) {
    static final int ROOF_SIDE = roofSide(VAPOR.side());
    static final int WIND_SIDE = windSide(ROOF_SIDE);
    static final int WIND_WORDS = 2 * WIND_SIDE * WIND_SIDE;
    static final int ROOF_WORDS = ROOF_SIDE * ROOF_SIDE;
    static final float FORCE = 0.12f;
    static final VaporWeatherWind CALM = new VaporWeatherWind(null, null);

    static int roofSide(int volumeSide) {
        return ((volumeSide + 2 * SECTION - 2) / SECTION) * SECTION;
    }

    static int windSide(int roofSide) {
        return roofSide / SECTION + 1;
    }

    record Roof(int x, int z, int side, int[] firstExposedY) {
        Roof(int x, int z, int[] firstExposedY) {
            this(x, z, ROOF_SIDE, firstExposedY);
        }

        boolean covers(Position origin) {
            return x == (origin.x() & -SECTION) && z == (origin.z() & -SECTION);
        }

        static Roof capture(ClientLevel level, Position origin, Roof previous) {
            int x = origin.x() & -SECTION;
            int z = origin.z() & -SECTION;
            int[] oldHeights = previous != null && previous.side == ROOF_SIDE && previous.covers(origin)
                    ? previous.firstExposedY : null;
            int[] heights = oldHeights == null ? new int[ROOF_WORDS] : oldHeights;
            var chunks = level.getChunkSource();
            for (int dz = 0; dz < ROOF_SIDE; dz += SECTION) {
                for (int dx = 0; dx < ROOF_SIDE; dx += SECTION) {
                    var chunk = chunks.getChunkNow((x + dx) >> 4, (z + dz) >> 4);
                    for (int j = 0; j < SECTION; j++) {
                        int row = (dz + j) * ROOF_SIDE + dx;
                        for (int i = 0; i < SECTION; i++) {
                            // Unknown columns have no confirmed opening to the sky.
                            int height = chunk == null ? Integer.MAX_VALUE
                                    : chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, i, j) + 1;
                            if (heights[row + i] != height) {
                                if (heights == oldHeights) heights = oldHeights.clone();
                                heights[row + i] = height;
                            }
                        }
                    }
                }
            }
            return heights == oldHeights ? previous : new Roof(x, z, heights);
        }
    }

    static VaporWeatherWind sample(Roof roof) {
        float[] vectors = WeatherClient.sampleWindCenters((roof.x() >> 4) - 1, (roof.z() >> 4) - 1, windSide(roof.side()));
        return new VaporWeatherWind(roof, vectors);
    }

    boolean active() {
        return vectors != null;
    }

    void addForce(Position origin, int x, int y, int z, float[] wind) {
        int columnX = origin.x() - roof.x() + x;
        int columnZ = origin.z() - roof.z() + z;
        if (origin.y() + y < roof.firstExposedY()[columnX + roof.side() * columnZ]) return;
        // The first wind knot is eight blocks before the first roof column.
        float gridX = (columnX + 8.5f) / SECTION;
        float gridZ = (columnZ + 8.5f) / SECTION;
        int ix = (int) gridX, iz = (int) gridZ;
        float dx = gridX - ix, dz = gridZ - iz;
        int side = windSide(roof.side());
        int near = 2 * (ix + side * iz);
        int far = near + 2 * side;
        wind[0] += FORCE * mix(mix(vectors[near], vectors[near + 2], dx),
                mix(vectors[far], vectors[far + 2], dx), dz);
        wind[2] += FORCE * mix(mix(vectors[near + 1], vectors[near + 3], dx),
                mix(vectors[far + 1], vectors[far + 3], dx), dz);
    }

    private static float mix(float a, float b, float portion) {
        return a + (b - a) * portion;
    }
}
