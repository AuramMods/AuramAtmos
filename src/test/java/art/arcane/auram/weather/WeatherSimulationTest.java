package art.arcane.auram.weather;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class WeatherSimulationTest {
    @Test
    public void weatherDebugOmitsRedundantHealthyStats() {
        var stats = new WeatherSimulation.Stats(37.98, 1000, 1, 16641, 16641, 16641, 0);
        assertEquals("38.0/1000 ms", stats.debugValue());
    }

    @Test
    public void weatherDebugKeepsCoverageGapsAndStaleAge() {
        var stats = new WeatherSimulation.Stats(49.8, 500, 2, 100, 90, 80, 2400);
        assertEquals("49.8/500 ms | 2.0x | updated 80/90 | climate 90/100 | oldest 2.4 s", stats.debugValue());

        var startup = new WeatherSimulation.Stats(1, 1000, 1, 100, 0, 0, -1);
        assertEquals("1.0/1000 ms | climate 0/100", startup.debugValue());
    }

    @Rule
    public final TemporaryFolder world = new TemporaryFolder();

    @Test(timeout = 10000)
    public void portalViewKeepsWeatherActiveInAnUnoccupiedDimension() throws Exception {
        var destination = new WeatherSweep.Center(211, -75);
        long wet = WeatherClimate.pack(64, 0.9f, 0.7f, true, false, false);
        var climate = new WeatherClimate(wet, wet, wet, wet);
        var storm = new WeatherAnomaly(destination.x(), destination.z(), 1, 1000, 1, -1, 0, 0);
        try (var simulation = new WeatherSimulation(world.getRoot().toPath(), 3, null)) {
            simulation.capture(destination.x(), destination.z(), climate);
            simulation.capture(destination.x() + 5, destination.z(), climate);
            simulation.input(new WeatherSimulation.Input(List.of(), 13000, 1, 32, 250, 1, true,
                    List.of(storm), WeatherSpeed.NORMAL, 0, List.of(destination)));
            assertEquals(1, awaitCell(simulation, destination.x(), destination.z()).precipitation(), 0);
            assertEquals(81, simulation.stats().requested());
            assertNull(simulation.cell(destination.x() + 5, destination.z()));

            assertTrue(simulation.pause());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (simulation.cell(destination.x(), destination.z()) != null && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertNull(simulation.cell(destination.x(), destination.z()));
        }
    }

    @Test(timeout = 10000)
    public void restoresAChasedCellAndAnIndependentFieldFromDisk() throws Exception {
        var directory = world.getRoot().toPath();
        int x = -1;
        int z = 0;
        var center = new WeatherSweep.Center(x, z);
        var input = new WeatherSimulation.Input(List.of(center), 20000, 0, 5, 250, 0.15, true, List.of(), WeatherSpeed.NORMAL);
        long wet = WeatherClimate.pack(64, 0.9f, 0.7f, true, false, false);
        WeatherSimulation.Cell previous;
        try (var simulation = new WeatherSimulation(directory, 3, null)) {
            simulation.capture(x, z, new WeatherClimate(wet, wet, wet, wet));
            simulation.input(input);
            previous = awaitCell(simulation, x, z);
            assertEquals(6.5f, simulation.readField("example:flux", 900, -140, 6.5f).get(2, TimeUnit.SECONDS), 0);
            simulation.writeField("example:flux", 900, -140, 7.5f, 6.5f).get(2, TimeUnit.SECONDS);
        }
        try (var reopened = new WeatherSimulation(directory, 3, null)) {
            assertEquals(7.5f, reopened.readField("example:flux", 900, -140, 6.5f).get(2, TimeUnit.SECONDS), 0);
            reopened.input(new WeatherSimulation.Input(List.of(center), 8000, 0, 5, 250, 0.15, true, List.of(), WeatherSpeed.NORMAL));
            var updated = awaitCell(reopened, x, z);
            assertTrue(updated.sample().humidity() < previous.sample().humidity());
            assertTrue(previous.sample().humidity() - updated.sample().humidity() < 0.08f);
            assertEquals(121, reopened.stats().requested());
            assertEquals(1, reopened.stats().eligible());
            assertEquals(1, reopened.stats().refreshed());
        }
    }

    @Test(timeout = 10000)
    public void spreadsForcedHumidityAndPressureBeyondTheModifier() throws Exception {
        var center = new WeatherSweep.Center(0, 0);
        long wet = WeatherClimate.pack(64, 0.8f, 0.7f, true, false, false);
        var climate = new WeatherClimate(wet, wet, wet, wet);
        try (var simulation = new WeatherSimulation(world.getRoot().toPath(), 42, null)) {
            for (int x = -3; x <= 3; x++) simulation.capture(x, 0, climate);
            simulation.input(new WeatherSimulation.Input(List.of(center), 8000, 0, 5, 250, 1, true, List.of(), WeatherSpeed.NORMAL));
            // Wait for the starting field to finish its own neighbor exchange before comparing.
            Thread.sleep(800);
            float humidity = awaitCell(simulation, 2, 0).sample().humidity();
            float pressure = simulation.cell(2, 0).sample().pressure();
            var storm = new WeatherAnomaly(0, 0, 0, 1000, 1, -1, 0, 0);
            assertEquals(0, storm.weight(2, 0, 0), 0);
            simulation.input(new WeatherSimulation.Input(List.of(center), 8000, 0, 5, 250, 1, true, List.of(storm), WeatherSpeed.NORMAL));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            WeatherModel.Sample fringe;
            do {
                Thread.sleep(20);
                fringe = simulation.cell(2, 0).sample();
            } while ((fringe.humidity() <= humidity + 0.001f || fringe.pressure() >= pressure - 0.001f)
                    && System.nanoTime() < deadline);
            assertTrue(fringe.humidity() > humidity + 0.001f);
            assertTrue(fringe.pressure() < pressure - 0.001f);
            assertEquals(1, simulation.cell(0, 0).precipitation(), 0);
            assertNull(simulation.cell(2, 1));
        }
    }

    @Test(timeout = 10000)
    public void aBoostReschedulesTheWorkerAndChasesAtTheFullStepSize() throws Exception {
        var center = new WeatherSweep.Center(0, 2);
        var players = List.of(center);
        long wet = WeatherClimate.pack(64, 0.9f, 0.7f, true, false, false);
        var climate = new WeatherClimate(wet, wet, wet, wet);
        try (var simulation = new WeatherSimulation(world.getRoot().toPath(), 3, null)) {
            simulation.capture(center.x(), center.z(), climate);
            simulation.input(new WeatherSimulation.Input(players, 20_000, 0, 5, 1_000, 0.75,
                    true, List.of(), WeatherSpeed.NORMAL));
            float initialHumidity = awaitCell(simulation, center.x(), center.z()).sample().humidity();

            var speed = WeatherSpeed.NORMAL.change(10, 5, System.nanoTime());
            simulation.input(new WeatherSimulation.Input(players, 8_000, 0, 5, 1_000, 0.75,
                    true, List.of(), speed));
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(800);
            while (simulation.stats().multiplier() != 10 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(10, simulation.stats().multiplier(), 0);
            assertEquals(100, simulation.stats().intervalMillis());
            assertTrue(initialHumidity - simulation.cell(center.x(), center.z()).sample().humidity() > 0.08f);
        }
    }

    @Test(timeout = 10000)
    public void pausesPrecipitationWhenPlayersLeaveAndResumesWhenTheyReturn() throws Exception {
        var occupied = new WeatherSimulation.Input(List.of(new WeatherSweep.Center(0, 0)), 0, 0,
                5, 250, 0.15, true, List.of(), WeatherSpeed.NORMAL);
        long warm = WeatherClimate.pack(64, 0.9f, 0.7f, true, false, false);
        for (var mode : List.of(WeatherSimulation.Mode.OVERWORLD, WeatherSimulation.Mode.ATUM,
                WeatherSimulation.Mode.MARS, WeatherSimulation.Mode.VENUS, WeatherSimulation.Mode.MERCURY,
                WeatherSimulation.Mode.TWILIGHT)) {
            try (var simulation = new WeatherSimulation(world.newFolder(mode.name()).toPath(), 0, null, mode)) {
                assertFalse(simulation.pause());
                simulation.capture(0, 0, new WeatherClimate(warm, warm, warm, warm));
                simulation.input(occupied);
                awaitCell(simulation, 0, 0);

                assertTrue(simulation.pause());
                assertFalse(simulation.pause());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (simulation.stats() != null && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                }
                assertNull(simulation.stats());
                assertNull(simulation.cell(0, 0));

                simulation.input(occupied);
                awaitCell(simulation, 0, 0);
            }
        }
    }

    @Test(timeout = 10000)
    public void sandstormPlanetsUseDryFieldsAndEmitOnlyDust() throws Exception {
        var atum = new WeatherModel(42);
        var mars = new WeatherModel(42, false, WeatherSimulation.Mode.MARS.dustScale);
        var venus = new WeatherModel(42, false, WeatherSimulation.Mode.VENUS.dustScale);
        assertEquals(atum.wind(12.5, -17.5, 300), mars.wind(25.0, -35.0, 300));
        assertEquals(mars.wind(25.0, -35.0, 300), venus.wind(50.0, -70.0, 300));
        assertTrue(Math.abs(atum.drySample(12, -18, 300).pressure()
                - mars.drySample(25, -35, 300).pressure()) < 0.06f);
        assertTrue(Math.abs(mars.drySample(25, -35, 300).pressure()
                - venus.drySample(50, -70, 300).pressure()) < 0.06f);

        var forcing = new WeatherAnomaly(0, 0, 4, Long.MAX_VALUE, 1, 1, 2, 0);
        var input = new WeatherSimulation.Input(List.of(new WeatherSweep.Center(0, 0)), 0, 0,
                5, 250, 1, true, List.of(forcing), WeatherSpeed.NORMAL);
        for (var mode : List.of(WeatherSimulation.Mode.MARS, WeatherSimulation.Mode.VENUS, WeatherSimulation.Mode.MERCURY)) {
            try (var simulation = new WeatherSimulation(world.newFolder(mode.name()).toPath(), 42, null, mode)) {
                simulation.input(input);
                var cell = awaitCell(simulation, 0, 0);
                assertEquals(0f, cell.sample().humidity(), 0f);
                assertEquals(0f, cell.precipitation(), 0f);
                assertFalse(cell.snow());
                assertTrue(cell.haboob() > 0.9f);
                assertTrue(WeatherCellEncoding.haboob(WeatherCellEncoding.encode(cell)) > 0.9f);
            }
        }
    }

    @Test(timeout = 10000)
    public void fluxOnlyDimensionsKeepSeparateFieldsAndPauseDecayWithoutPlayers() throws Exception {
        var occupied = new WeatherSimulation.Input(List.of(new WeatherSweep.Center(0, 0)), 0, 0,
                24, 1000, 0.15, true, List.of(), WeatherSpeed.NORMAL);
        long source = WeatherSweep.key(0, 0);
        var mode = WeatherSimulation.Mode.FLUX_ONLY;
        try (var first = new WeatherSimulation(world.newFolder("first").toPath(), 0, null, mode);
             var second = new WeatherSimulation(world.newFolder("second").toPath(), 0, null, mode)) {
            first.captureFlux(0, 0, 0.8f);
            second.captureFlux(0, 0, 0.25f);
            first.input(occupied);
            awaitFlux(first, source, 0.8f);
            assertTrue(first.fluxSnapshot().airborne().get(WeatherSweep.key(4, 0)) > 0f);
            assertNull(first.cell(0, 0));
            assertTrue(second.fluxSnapshot().intensity().isEmpty());

            assertTrue(first.pause());
            awaitFlux(first, source, 0f);
            first.captureFlux(0, 0, 0f);
            assertEquals(0f, first.readField("auram:thaumcraft_flux", 0, 0, -1f).get(2, TimeUnit.SECONDS), 0);
            Thread.sleep(1100);
            assertTrue(first.fluxSnapshot().intensity().isEmpty());

            first.input(occupied);
            second.input(occupied);
            awaitFlux(first, source, 0.8f * 0.99f);
            awaitFlux(second, source, 0.25f);
            assertNull(second.cell(0, 0));
        }
    }

    @Test(timeout = 10000)
    public void upgradingAFluxDimensionToFullWeatherRetainsFluxAndProducesPrecipitation() throws Exception {
        var directory = world.getRoot().toPath();
        var players = List.of(new WeatherSweep.Center(0, 0));
        var storm = new WeatherAnomaly(0, 0, 1, 1000, 1, -1, 0.5f, 0);
        var input = new WeatherSimulation.Input(players, 13000, 1, 5, 250, 1,
                true, List.of(storm), WeatherSpeed.NORMAL);
        try (var passive = new WeatherSimulation(directory, 3, null, WeatherSimulation.Mode.FLUX_ONLY)) {
            passive.captureFlux(0, 0, 0.5f);
            passive.input(input);
            awaitFlux(passive, WeatherSweep.key(0, 0), 0.5f);
            assertNull(passive.cell(0, 0));
        }

        long warm = WeatherClimate.pack(64, 0.9f, 0.7f, true, false, false);
        long cold = WeatherClimate.pack(64, 0.9f, 0.0f, true, false, false);
        try (var fullWeather = new WeatherSimulation(directory, 3, null, WeatherSimulation.Mode.TWILIGHT)) {
            fullWeather.capture(0, 0, new WeatherClimate(warm, warm, warm, warm));
            fullWeather.capture(1, 0, new WeatherClimate(cold, cold, cold, cold));
            fullWeather.input(input);
            var rain = awaitCell(fullWeather, 0, 0);
            var snow = awaitCell(fullWeather, 1, 0);
            assertTrue(rain.precipitation() > 0.25f && !rain.snow());
            assertTrue(snow.precipitation() > 0.25f && snow.snow());
            awaitFlux(fullWeather, WeatherSweep.key(0, 0), 0.5f);
        }
    }

    @Test(timeout = 10000)
    public void glacioEncodesSnowEvenForWarmColumns() throws Exception {
        long warm = WeatherClimate.pack(64, 0.9f, 0.7f, true, false, false);
        var storm = new WeatherAnomaly(0, 0, 1, 1000, 1, -1, 0.5f, 0);
        var input = new WeatherSimulation.Input(List.of(new WeatherSweep.Center(0, 0)), 13000, 1,
                5, 250, 1, true, List.of(storm), WeatherSpeed.NORMAL);
        try (var glacio = new WeatherSimulation(world.getRoot().toPath(), 3, null, WeatherSimulation.Mode.GLACIO)) {
            glacio.capture(0, 0, new WeatherClimate(warm, warm, warm, warm));
            glacio.input(input);
            var cell = awaitCell(glacio, 0, 0);
            assertTrue(cell.precipitation() > 0.25f);
            assertTrue(cell.snow());
            assertTrue(WeatherCellEncoding.snow(WeatherCellEncoding.encode(cell)));
        }
    }

    private static void awaitFlux(WeatherSimulation simulation, long source, float expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (Math.abs(simulation.fluxSnapshot().intensity().get(source) - expected) > 1e-6f && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(expected, simulation.fluxSnapshot().intensity().get(source), 1e-6f);
    }

    private static WeatherSimulation.Cell awaitCell(WeatherSimulation simulation, int x, int z)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (simulation.stats() == null && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        var cell = simulation.cell(x, z);
        assertNotNull(simulation.stats());
        assertNotNull(cell);
        return cell;
    }
}
