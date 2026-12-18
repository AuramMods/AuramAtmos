package art.arcane.auram.weather;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WeatherClimateTest {
    @Test
    public void preservesLegacyClimateAndAveragesTheNewSurfaceFlags() {
        long legacy = 1L << 49 | 1L << 48 | 512L << 32 | 32768L << 16 | 63;
        long ocean = WeatherClimate.pack(63, 0.5f, 0.5f, true, true, true);
        long pond = WeatherClimate.pack(63, 0.5f, 0.5f, true, true, false);
        long land = WeatherClimate.pack(63, 0.5f, 0.5f, true, false, false);
        assertFalse(WeatherClimate.hasSurfaceData(legacy));
        assertTrue(WeatherClimate.hasSurfaceData(land));
        var climate = new WeatherClimate(legacy, ocean, pond, land).average();
        assertEquals(0.5f, climate.downfall(), 0.00002f);
        assertEquals(0.5f, climate.warm(), 0);
        assertEquals(1.0f, climate.wetFraction(), 0);
        assertEquals(0.5f, climate.waterFraction(), 0);
        assertEquals(0.25f, climate.oceanFraction(), 0);
    }
}
