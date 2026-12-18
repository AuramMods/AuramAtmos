package art.arcane.auram.weather;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WeatherCellEncodingTest {
    @Test
    public void encodesSignedWindAndDistinguishesDryFromUnknown() {
        assertFalse(WeatherCellEncoding.valid(WeatherCellEncoding.encode(null)));
        var sample = new WeatherModel.Sample(0.7f, 0.65f, -0.45f, 0.72f);
        int cell = WeatherCellEncoding.encode(new WeatherSimulation.Cell(sample, 0, 1, true));
        assertTrue(WeatherCellEncoding.valid(cell));
        assertTrue(WeatherCellEncoding.snow(cell));
        assertEquals(0, WeatherCellEncoding.precipitation(cell), 0);
        assertEquals(sample.windX(), WeatherCellEncoding.windX(cell), 1f / 63);
        assertEquals(sample.windZ(), WeatherCellEncoding.windZ(cell), 1f / 63);
        assertEquals(sample.humidity(), WeatherCellEncoding.humidity(cell), 1f / 63);
        assertEquals(sample.pressure(), WeatherCellEncoding.pressure(cell), 1f / 63);
    }

    @Test
    public void anomalyIsLocalAndExpiresAtTheSpecifiedTick() {
        var modifier = new WeatherAnomaly(-2, 3, 5, 25, 0.5f, -0.7f, -0.5f, 0.5f);
        assertEquals(1, modifier.weight(-2, 3, 24), 0);
        assertEquals(0.648f, modifier.weight(-7, 3, 24), 0.000001f);
        assertTrue(modifier.weight(-6, 7, 24) < modifier.weight(-6, 3, 24));
        assertEquals(0, modifier.weight(-7, 8, 24), 0);
        assertTrue(modifier.weight(-8, 3, 24) > 0);
        assertEquals(0, modifier.weight(-9, 3, 24), 0);
        assertEquals(0, modifier.weight(-2, 3, 25), 0);
        var dry = new WeatherModel.Sample(0.4f, 0.4f, 0, 0);
        var target = dry.withAnomaly(modifier.humidity(), modifier.pressure(), modifier.windX(), modifier.windZ());
        assertEquals(0, dry.precipitation(), 0);
        assertTrue(target.precipitation() > 0.7f);
        assertTrue(target.windX() < 0 && target.windZ() > 0);
    }
}
