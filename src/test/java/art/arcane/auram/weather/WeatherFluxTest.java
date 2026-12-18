package art.arcane.auram.weather;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WeatherFluxTest {
    private static final WeatherModel.Wind CALM = new WeatherModel.Wind(0f, 0f);
    @Rule
    public final TemporaryFolder world = new TemporaryFolder();

    @Test
    public void remembersEmittersAcrossRestartsAndKeepsTheirDecay() throws Exception {
        var directory = world.getRoot().toPath();
        var centers = List.of(new WeatherSweep.Center(-64, 0));
        try (var regions = new WeatherRegionStore(directory, 16)) {
            var flux = new WeatherFlux();
            flux.capture(-64, 0, 0.5f);
            flux.capture(-64, 0, 0.9f);
            flux.drain(regions, Long.MAX_VALUE);
            flux.update(regions, centers, 24, false, key -> CALM);
            assertEquals(0.9f, flux.snapshot().intensity().get(WeatherSweep.key(-64, 0)), 0);
            assertTrue(flux.snapshot().intensity().size() > 1);
        }
        try (var regions = new WeatherRegionStore(directory, 16)) {
            var flux = new WeatherFlux();
            flux.update(regions, centers, 4, false, key -> CALM);
            assertEquals(0.9f, flux.snapshot().intensity().get(WeatherSweep.key(-64, 0)), 0);
            assertEquals(0f, flux.snapshot().intensity().get(WeatherSweep.key(-59, 0)), 0);
            flux.capture(-64, 0, 0f);
            flux.drain(regions, Long.MAX_VALUE);
            flux.update(regions, centers, 4, false, key -> CALM);
            assertEquals(0.9f * 0.99f, flux.snapshot().intensity().get(WeatherSweep.key(-64, 0)), 0.00001f);
            assertTrue(flux.snapshot().intensity().size() > 1);
        }
        try (var regions = new WeatherRegionStore(directory, 16)) {
            var flux = new WeatherFlux();
            flux.update(regions, centers, 4, false, key -> CALM);
            assertEquals(0.9f * 0.99f * 0.99f, flux.snapshot().intensity().get(WeatherSweep.key(-64, 0)), 0.00001f);
            for (int i = 0; i < 650; i++) flux.update(regions, centers, 4, false, key -> CALM);
            assertTrue(flux.snapshot().intensity().isEmpty());
            assertTrue(regions.region(-64, 0).occupied("auram:thaumcraft_flux").isEmpty());
        }
    }

    @Test
    public void measuredFluxFromExistingSavesIsAFloorForEveryPass() throws Exception {
        var directory = world.getRoot().toPath();
        var centers = List.of(new WeatherSweep.Center(0, 0));
        try (var regions = new WeatherRegionStore(directory, 16)) {
            regions.region(0, 0).putFloat("auram:thaumcraft_flux", WeatherRegionStore.slot(0, 0), 0.5f, 0f);
            var flux = new WeatherFlux();
            flux.update(regions, centers, 24, false, key -> CALM);
            assertEquals(0.5f, flux.snapshot().intensity().get(WeatherSweep.key(0, 0)), 0);

            flux.capture(0, 0, 0.3f);
            flux.drain(regions, Long.MAX_VALUE);
            for (int i = 0; i < 10; i++) flux.update(regions, centers, 24, false, key -> CALM);
            assertEquals(0.5f * (float) Math.pow(0.99, 10), flux.snapshot().intensity().get(WeatherSweep.key(0, 0)), 0.00001f);
            for (int i = 0; i < 90; i++) flux.update(regions, centers, 24, false, key -> CALM);
            assertEquals(0.3f, flux.snapshot().intensity().get(WeatherSweep.key(0, 0)), 0);
        }
    }

    @Test
    public void blendsAPlumeFromOutsideTheWindowAndRetainsOnlyTheSource() throws Exception {
        try (var regions = new WeatherRegionStore(world.getRoot().toPath(), 16)) {
            var flux = new WeatherFlux();
            flux.capture(10, 0, 0.8f);
            flux.drain(regions, Long.MAX_VALUE);
            var centers = List.of(new WeatherSweep.Center(0, 0));
            flux.update(regions, centers, 5, true, key -> CALM);
            var plume = flux.snapshot();
            assertEquals(0f, plume.intensity().get(WeatherSweep.key(10, 0)), 0f);
            assertTrue(plume.intensity().get(WeatherSweep.key(5, 0)) > plume.intensity().get(WeatherSweep.key(4, 0)));
            assertTrue(plume.intensity().get(WeatherSweep.key(3, 0)) > 0f);
            assertEquals(0f, plume.intensity().get(WeatherSweep.key(2, 0)), 0f);
            assertEquals(0L, regions.region(3, 0).get("auram:thaumcraft_flux", WeatherRegionStore.slot(3, 0), 0L));
        }
    }

    @Test
    public void steadyWindMovesThePlumeDownwindWhileTheSourceStaysAnchored() throws Exception {
        try (var regions = new WeatherRegionStore(world.getRoot().toPath(), 16)) {
            var flux = new WeatherFlux();
            flux.capture(0, 0, 0.8f);
            flux.drain(regions, Long.MAX_VALUE);
            var centers = List.of(new WeatherSweep.Center(0, 0));
            long center = WeatherSweep.key(0, 0);
            long west = WeatherSweep.key(-5, 0);
            long east = WeatherSweep.key(5, 0);

            flux.update(regions, centers, 16, false, key -> CALM);
            float calm = flux.snapshot().intensity().get(east);
            assertEquals(calm, flux.snapshot().intensity().get(west), 0f);
            assertTrue(calm > 0.15f);
            for (int i = 0; i < 12; i++) {
                flux.update(regions, centers, 16, false, key -> new WeatherModel.Wind(1f, 0f));
            }
            var plume = flux.snapshot();
            assertTrue(plume.airborne().get(east) > calm * 2f);
            assertEquals(0f, plume.airborne().get(west), 0f);
            assertTrue(plume.airborne().get(WeatherSweep.key(7, 0)) > 0.15f);
            assertEquals(0f, plume.airborne().get(WeatherSweep.key(8, 0)), 0f);
            assertEquals(0f, plume.airborne().get(center), 0f);
            assertEquals(0.8f, plume.intensity().get(center), 0f);

            for (int i = 0; i < 12; i++) {
                flux.update(regions, centers, 16, false, key -> new WeatherModel.Wind(-1f, 0f));
            }
            assertTrue(flux.snapshot().airborne().get(west) > calm * 2f);
            assertEquals(0f, flux.snapshot().airborne().get(east), 0f);
        }
    }
}
