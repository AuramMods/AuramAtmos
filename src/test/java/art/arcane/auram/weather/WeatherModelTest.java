package art.arcane.auram.weather;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WeatherModelTest {
    @Test
    public void moderateHumidityCanRainInDeepLows() {
        assertEquals(0, WeatherModel.precipitation(0.15f, 0), 0);
        assertEquals(0, WeatherModel.precipitation(0.44f, 0), 0);
        assertEquals(0.0625f, WeatherModel.precipitation(0.50f, 0.10f), 0.000001f);
        assertEquals(0.20f, WeatherModel.precipitation(0.60f, 0), 0.000001f);
        assertEquals(1, WeatherModel.precipitation(1, 0), 0);
    }

    @Test
    public void humidAirCanRainAtModeratePressure() {
        assertEquals(0.55f, WeatherModel.precipitation(0.80f, 0.50f), 0.000001f);
        assertEquals(0.246125f, WeatherModel.precipitation(0.80f, 0.625f), 0.000001f);
        assertEquals(0.09453125f, WeatherModel.precipitation(1, 0.75f), 0.000001f);
        assertEquals(0, WeatherModel.precipitation(1, 0.80f), 0);
        assertEquals(0, WeatherModel.precipitation(1, 1), 0);
    }

    @Test
    public void twilightProducesLessHumidityAndSuppressesLightRain() {
        var overworld = new WeatherModel(42);
        var twilight = new WeatherModel(42, true);
        var forest = new WeatherModel.Climate(0.8f, 0.7f, 1, 0.2f, 0);
        var normal = overworld.sample(-100, 35, 20000, 120, forest);
        var drier = twilight.sample(-100, 35, 20000, 120, forest);
        assertEquals(normal.humidity() * 0.85f, drier.humidity(), 0.000001f);
        assertEquals(normal.pressure(), drier.pressure(), 0);

        var shower = new WeatherModel.Sample(0.8f, 0.5f, 0, 0);
        assertEquals(0.55f, overworld.precipitation(shower), 0.000001f);
        assertEquals(Math.pow(0.55, 1.5), twilight.precipitation(shower), 0.000001);
        assertEquals(0, twilight.precipitation(new WeatherModel.Sample(0.1f, 0, 0, 0)), 0);
        assertEquals(1, twilight.precipitation(new WeatherModel.Sample(1, 0, 0, 0)), 0);
    }

    @Test
    public void twilightWindBandsCoverMoreGroundAtTheSameStrength() {
        var overworld = new WeatherModel(42);
        var twilight = new WeatherModel(42, true);
        assertEquals(overworld.wind(300, -150, 120), twilight.wind(400, -200, 120));
        assertEquals(overworld.wind(336, -147, 120), twilight.wind(448, -196, 120));
        assertTrue(!twilight.wind(400, -200, 120).equals(twilight.wind(448, -196, 120)));
    }

    @Test
    public void shorterPassesRetainChaseRate() {
        double fraction = WeatherModel.alpha(0.15, 250);
        assertEquals(0.15, 1 - Math.pow(1 - fraction, 4), 0.000001);
        assertEquals(1, WeatherModel.alpha(1, 250), 0);
    }

    @Test
    public void climateModulatesHumidityWhilePressureAndWindIgnoreIt() {
        var model = new WeatherModel(42);
        var dry = new WeatherModel.Climate(0, 1, 0, 0, 0);
        var forest = new WeatherModel.Climate(0.8f, 0.7f, 1, 0, 0);
        var afternoon = model.sample(-100, 35, 8000, 120, forest);
        var evening = model.sample(-100, 35, 20000, 120, forest);
        var desert = model.sample(-100, 35, 20000, 120, dry);
        assertTrue(afternoon.humidity() < evening.humidity());
        assertTrue(desert.humidity() <= 0.15f);
        assertEquals(afternoon.pressure(), evening.pressure(), 0);
        assertEquals(evening.pressure(), desert.pressure(), 0);
        assertEquals(evening.windX(), desert.windX(), 0);
        assertEquals(evening.windZ(), desert.windZ(), 0);
        assertEquals(evening, model.sample(-100, 35, 20000, 120, forest));
    }

    @Test
    public void passingFrontsBringAfternoonRainToPlains() {
        var model = new WeatherModel(42);
        var plains = new WeatherModel.Climate(0.4f, 0.8f, 1, 0, 0);
        var desert = new WeatherModel.Climate(0, 1, 0, 0, 0);
        float minHumidity = 1;
        float maxHumidity = 0;
        int rainy = 0;
        int samples = 0;
        for (int second = 0; second < 3600; second += 120) {
            for (int x = -96; x <= 96; x += 12) {
                for (int z = -96; z <= 96; z += 12) {
                    var weather = model.sample(x, z, 8_000, second, plains);
                    minHumidity = Math.min(minHumidity, weather.humidity());
                    maxHumidity = Math.max(maxHumidity, weather.humidity());
                    if (weather.precipitation() >= 0.035f) rainy++;
                    assertEquals(0, model.sample(x, z, 8_000, second, desert).precipitation(), 0);
                    samples++;
                }
            }
        }
        assertTrue(maxHumidity - minHumidity > 0.4f);
        assertTrue(rainy > samples * 0.015 && rainy < samples * 0.25);
    }

    @Test
    public void waterAddsLocalMoistureAndTemperateOceansAddMore() {
        var model = new WeatherModel(42);
        var drySurface = model.sample(0, 0, 8000, 100, new WeatherModel.Climate(0.5f, 0.5f, 1, 0, 0));
        var water = model.sample(0, 0, 8000, 100, new WeatherModel.Climate(0.5f, 0.5f, 1, 1, 0));
        var ocean = model.sample(0, 0, 8000, 100, new WeatherModel.Climate(0.5f, 0.5f, 1, 1, 1));
        assertEquals(0.055f, water.humidity() - drySurface.humidity(), 0.0001f);
        assertTrue(ocean.humidity() > water.humidity() + 0.15f);
        assertEquals(drySurface.pressure(), ocean.pressure(), 0);
        assertEquals(drySurface.windX(), ocean.windX(), 0);
        assertEquals(drySurface.windZ(), ocean.windZ(), 0);
    }

    @Test
    public void onshoreWindCarriesOceanMoistureFarEnoughForCoastalShowers() {
        assertTrue(inlandRain(1, true) > 0.05f);
        assertEquals(0, inlandRain(1, false), 0);
        assertEquals(0, inlandRain(-1, true), 0);
    }

    private static float inlandRain(int direction, boolean ocean) {
        var model = new WeatherModel(42);
        var water = new WeatherModel.Climate(0.5f, 0.5f, 1, 1, ocean ? 1 : 0);
        var land = new WeatherModel.Climate(0.4f, 0.65f, 1, 0, 0);
        float wind = direction * 0.55f;
        var sea = new WeatherModel.Sample(model.sample(0, 0, 8000, 100, water).humidity(), 0.25f, wind, 0);
        var coast = new WeatherModel.Sample(model.sample(0, 0, 8000, 100, land).humidity(), 0.25f, wind, 0);
        var pass = WeatherModel.Transport.forPass(0.15, 1000);
        int radius = 40;
        WeatherModel.Sample[] row = new WeatherModel.Sample[radius * 2 + 1];
        Arrays.fill(row, 0, radius, sea);
        Arrays.fill(row, radius, row.length, coast);
        for (int tick = 0; tick < 20; tick++) {
            var old = row;
            WeatherModel.Snapshot snapshot = (x, z) -> old[Math.max(0, Math.min(old.length - 1, x + radius))];
            row = new WeatherModel.Sample[old.length];
            for (int x = -radius; x <= radius; x++) {
                var target = x < 0 ? sea : coast;
                var local = old[x + radius].chase(target, 0.15f);
                row[x + radius] = model.transport(local, target, x, 0, tick, pass, snapshot);
            }
        }
        return row[radius + 8].precipitation();
    }

    @Test
    public void visitsOverlappingPlayersNearestFirstWithoutDuplicates() {
        var first = new WeatherSweep.Center(0, 0);
        var second = new WeatherSweep.Center(1, 0);
        var coverage = WeatherSweep.coverage(List.of(first, second, first), 1);
        assertEquals(12, coverage.order().size());
        assertEquals(WeatherSweep.key(0, 0), coverage.order().getLong(0));
        assertEquals(WeatherSweep.key(1, 0), coverage.order().getLong(1));
        assertEquals(12, coverage.regions().values().stream().mapToInt(java.util.BitSet::cardinality).sum());
    }
    @Test
    public void aForcedStormLeavesARainyTailThatFollowsTheWind() {
        for (int interval : new int[]{250, 1000, 10000}) {
            assertTail(1, interval);
            assertTail(-1, interval);
        }
    }

    @Test
    public void fasterWindsBendMoistureAndPressureIntoTheShear() {
        var model = new WeatherModel(9);
        var pass = WeatherModel.Transport.forPass(0.15, 1000);
        assertEquals(6.0f, pass.reach(), 0);
        assertEquals(8.0f, WeatherModel.Transport.forPass(0.15, 10000).reach(), 0.005f);
        var dry = new WeatherModel.Sample(0.25f, 0.60f, 1, 0);
        var bent = new WeatherModel.Sample(0.25f, 0.60f, 0, 1);
        var wet = new WeatherModel.Sample(1, 0, 1, 0);
        WeatherModel.Snapshot straight = (x, z) -> x <= -4 && z <= -2 ? wet : dry;
        WeatherModel.Snapshot shear = (x, z) -> x <= -4 && z <= -2 ? wet : x <= -1 ? bent : dry;
        var straightResult = model.transport(dry, dry, 0, 0, 0, pass, straight);
        var bentResult = model.transport(dry, dry, 0, 0, 0, pass, shear);
        assertTrue(bentResult.humidity() > straightResult.humidity() + 0.20f);
        assertTrue(bentResult.pressure() < straightResult.pressure() - 0.15f);
        assertEquals(dry.windX(), bentResult.windX(), 0);
        assertEquals(dry.windZ(), bentResult.windZ(), 0);
    }

    private static void assertTail(int direction, int interval) {
        var model = new WeatherModel(42);
        var pass = WeatherModel.Transport.forPass(1.0, interval);
        var natural = new WeatherModel.Sample(0.22f, 0.52f, direction, 0);
        var forced = new WeatherAnomaly(0, 0, 2, Long.MAX_VALUE, 1, -1, 0, 0);
        int halfWidth = 28;
        int halfDepth = 8;
        int width = halfWidth * 2 + 1;
        int depth = halfDepth * 2 + 1;
        WeatherModel.Sample[] field = new WeatherModel.Sample[width * depth];
        Arrays.fill(field, natural);
        int passes = Math.max(5, 12000 / interval);
        for (int tick = 0; tick < passes; tick++) {
            var previous = field;
            WeatherModel.Snapshot snapshot = (x, z) -> Math.abs(x) > halfWidth || Math.abs(z) > halfDepth
                    ? null : previous[x + halfWidth + width * (z + halfDepth)];
            field = new WeatherModel.Sample[field.length];
            for (int z = -halfDepth; z <= halfDepth; z++) {
                for (int x = -halfWidth; x <= halfWidth; x++) {
                    float source = forced.weight(x, z, tick);
                    var target = natural.withAnomaly(source, -source, 0, 0);
                    var transported = model.transport(target, target, x, z, tick * interval / 1000.0, pass, snapshot);
                    field[x + halfWidth + width * (z + halfDepth)] = transported.retainForcing(target, source, -source, 0, 0);
                }
            }
        }

        int distance = 7 * direction;
        assertEquals(0, forced.weight(distance, 0, 0), 0);
        assertEquals(1, field[halfWidth + width * halfDepth].precipitation(), 0);
        float tail = 0;
        for (int z = 0; z < depth; z++) {
            var downwind = field[halfWidth + distance + width * z];
            tail = Math.max(tail, downwind.precipitation());
            assertEquals(direction, downwind.windX(), 0);
            assertEquals(0, field[halfWidth - distance + width * z].precipitation(), 0);
        }
        assertTrue("Expected a rainy tail seven chunks downwind at " + interval + " ms, found " + tail, tail > 0.03f);
    }
}
