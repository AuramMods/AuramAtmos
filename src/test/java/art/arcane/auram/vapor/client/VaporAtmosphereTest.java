package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid.Position;
import org.junit.Test;

import java.util.HashSet;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class VaporAtmosphereTest {
    @Test
    public void capturedRainMatchesTheOriginalWorldSamplesAcrossBiomeAndSectionBoundaries() {
        VaporAtmosphere.updateBliss(unused -> null, unused -> false, null);
        try {
            var atmosphere = VaporAtmosphere.current();
            var weather = new VaporAtmosphere.Sample(0.05f, 0.4f, 0.5f, 0.0f, 0.0f);
            var origin = new Position(-267, -126, -17);
            var heightQueries = new HashSet<Position>();
            var precipitationQueries = new HashSet<Position>();
            var snapshot = VaporErosionSnapshot.capture(atmosphere, weather, origin, VaporAtmosphereTest::loaded,
                    (x, z) -> {
                        assertTrue(heightQueries.add(new Position(x, 0, z)));
                        return surface(x, z);
                    }, (x, y, z) -> {
                        assertTrue(precipitationQueries.add(new Position(x, y, z)));
                        return rainy(x, y, z);
                    });
            var expected = VaporVolume.Erosion.sample((x, y, z) -> {
                int worldX = origin.x() + x;
                int worldY = origin.y() + y;
                int worldZ = origin.z() + z;
                boolean precipitation = loaded(new Position(worldX, worldY, worldZ).section())
                        && rainy(worldX, Math.max(worldY, surface(worldX, worldZ)), worldZ);
                return atmosphere.lingering(weather, worldX, worldY, worldZ, precipitation);
            });
            var actual = snapshot.resolve();
            int step = 1 << VaporVolume.Erosion.SHIFT;
            int side = VaporVolume.Erosion.SIDE_SAMPLES;
            for (int z = 0; z < side; z++) for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) {
                assertEquals(expected.at(x * step, y * step, z * step), actual.at(x * step, y * step, z * step), 0.0f);
            }
            assertEquals(side * side, heightQueries.size());
            assertTrue(precipitationQueries.size() < side * side * side);
        } finally {
            VaporAtmosphere.clearBliss();
        }
    }

    private static int surface(int x, int z) {
        return 51 + Math.floorMod(x - z, 48);
    }

    private static boolean loaded(Position section) {
        return Math.floorMod(section.x() - section.y() + section.z(), 6) != 0;
    }

    private static boolean rainy(int x, int y, int z) {
        return (Math.floorDiv(x, 8) ^ Math.floorDiv(y, 13) ^ Math.floorDiv(z, 9)) % 3 != 0;
    }

    @Test
    public void ambientFogFollowsWeatherHeightAndDimension() {
        var fogOptions = Map.of("RainFog_amount", "0.07", "NETHER_HAZE_DENSITY", "0.77");
        VaporAtmosphere.updateBliss(fogOptions::get, unused -> false, null);
        try {
            var fog = VaporAtmosphere.current();
            var clear = fog.sample("minecraft:overworld", 6000, 0.0f);
            assertTrue(clear.clear());
            var rain = fog.sample("minecraft:overworld", 6000, 1.0f);
            assertEquals(0.5f, fog.lingering(rain, 0, 176, 0, true), 1e-6f);
            assertEquals(0.0f, fog.lingering(rain, 0, 176, 0, false), 0.0f);

            var morning = fog.sample("minecraft:overworld", 0, 0.0f);
            assertTrue(fog.lingering(morning, 0, 63, 0, false) > fog.lingering(morning, 0, 96, 0, false));
            var nether = fog.sample("minecraft:the_nether", 6000, 0.0f);
            assertTrue(fog.lingering(nether, 0, 63, 0, false) > 0.0f);
            assertTrue(fog.lingering(nether, 0, 96, 0, false) > fog.lingering(nether, 0, 63, 0, false));
        } finally {
            VaporAtmosphere.clearBliss();
        }
    }
}
