package art.arcane.auram.weather;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class VanillaPrecipitationTest {
    @Test
    public void vanillaPrecipitationStartsStrictlyAboveOneQuarter() {
        assertFalse(OverworldWeather.countsAsVanillaPrecipitation(Math.nextDown(0.25f)));
        assertFalse(OverworldWeather.countsAsVanillaPrecipitation(0.25f));
        assertTrue(OverworldWeather.countsAsVanillaPrecipitation(Math.nextUp(0.25f)));
    }
}
