package art.arcane.auram.weather;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class AtumWeatherTest {
    @Rule public final TemporaryFolder world = new TemporaryFolder();

    @Test
    public void bothHighPressureAndWindAreRequired() {
        assertEquals(0f, WeatherModel.haboob(new WeatherModel.Sample(0, 1f, 0.3f, 0)), 0);
        assertEquals(0f, WeatherModel.haboob(new WeatherModel.Sample(0, 0.5f, 0.9f, 0)), 0);
        float edge = WeatherModel.haboob(new WeatherModel.Sample(0, 0.7f, 0.65f, 0));
        assertTrue(edge > 0f && edge < 0.5f);
        assertEquals(1f, WeatherModel.haboob(new WeatherModel.Sample(0, 0.91f, 0, -0.9f)), 0);
    }

    @Test
    public void sharpFrontTapersAcrossThePacketBoundary() {
        var snapshot = new Long2ObjectOpenHashMap<WeatherSimulation.Cell>();
        var clear = haboobCell(0f);
        var storm = haboobCell(1f);
        for (int z = -3; z < 19; z++) {
            for (int x = -19; x < 19; x++) {
                snapshot.put(WeatherSweep.key(x, z), x < 0 ? clear : storm);
            }
        }

        var front = new HaboobFront();
        front.prepare(snapshot, -16, 0);
        assertEquals(0f, front.strength(12, 8), 0f);
        assertEquals(7f / 64f, front.strength(14, 8), 0f);
        assertEquals(22f / 64f, front.strength(15, 8), 0f);
        front.prepare(snapshot, 0, 0);
        assertEquals(42f / 64f, front.strength(0, 8), 0f);
        assertEquals(57f / 64f, front.strength(1, 8), 0f);
        assertEquals(1f, front.strength(3, 8), 0f);
        int packed = WeatherCellEncoding.encode(storm, front.strength(0, 8));
        assertEquals(42f / 64f, WeatherCellEncoding.haboob(packed), 1f / 63f);
        assertEquals(WeatherCellEncoding.windX(WeatherCellEncoding.encode(storm)), WeatherCellEncoding.windX(packed), 0f);
    }

    @Test
    public void missingNeighborsDoNotWeakenKnownStorms() {
        var snapshot = new Long2ObjectOpenHashMap<WeatherSimulation.Cell>();
        snapshot.put(WeatherSweep.key(0, 0), haboobCell(1f));
        var front = new HaboobFront();
        front.prepare(snapshot, 0, 0);
        assertEquals(1f, front.strength(0, 0), 0f);
        assertEquals(0f, front.strength(5, 5), 0f);
    }

    @Test
    public void sandsightMatchesTileAcrossTheSeamEvenDuringNativeStorms() {
        var snapshot = new Long2ObjectOpenHashMap<WeatherSimulation.Cell>();
        snapshot.put(WeatherSweep.key(-1, 0), haboobCell(0));
        org.junit.Assert.assertNull(HaboobFront.sample(snapshot, 0, 0));
        var calm = HaboobFront.sample(snapshot, -1, 0);
        assertEquals(0f, calm[0], 0f);
        assertEquals(.8f, calm[1], .02f);
        assertEquals(0f, calm[2], 0f);
        snapshot.put(WeatherSweep.key(0, 0), haboobCell(1));
        var front = new HaboobFront();
        front.prepare(snapshot, -16, 0);
        int packed = WeatherCellEncoding.encode(haboobCell(0), front.strength(15, 0));
        assertEquals(WeatherCellEncoding.haboob(packed), HaboobFront.sample(snapshot, -1, 0)[0], 0f);
    }

    private static WeatherSimulation.Cell haboobCell(float strength) {
        return new WeatherSimulation.Cell(new WeatherModel.Sample(0f, 0.9f, 0.8f, 0f), 0f, 1, false, strength);
    }

    @Test(timeout = 10000)
    public void distributesDryWeatherWithoutTerrainAndEncodesHaboobForRadar() throws Exception {
        var directory = world.getRoot().toPath();
        try (var simulation = new WeatherSimulation(directory, 42, null, WeatherSimulation.Mode.ATUM)) {
            var pressureAndWind = new WeatherAnomaly(0, 0, 4, 1000, 1f, 1f, 1f, 0f);
            simulation.captureFlux(0, 0, 0.6f);
            simulation.input(new WeatherSimulation.Input(List.of(new WeatherSweep.Center(0, 0)), 6000, 1,
                    5, 250, 0.15, true, List.of(pressureAndWind), WeatherSpeed.NORMAL));
            WeatherSimulation.Cell cell = null;
            for (int i = 0; i < 120 && cell == null; i++) {
                Thread.sleep(10);
                cell = simulation.cell(0, 0);
            }
            assertNotNull(cell);
            assertEquals(0.6f, simulation.fluxSnapshot().intensity().get(WeatherSweep.key(0, 0)), 0);
            assertEquals(0f, cell.sample().humidity(), 0);
            assertEquals(0f, cell.precipitation(), 0);
            assertFalse(cell.snow());
            int packed = WeatherCellEncoding.encode(cell);
            assertTrue(WeatherCellEncoding.haboob(packed) > 0.5f);
            assertTrue(WeatherRadarLayer.HABOOB.available(true));
            assertFalse(WeatherRadarLayer.PRECIPITATION.available(true));
            assertFalse(WeatherRadarLayer.HABOOB.available(false));
        }
    }
}
