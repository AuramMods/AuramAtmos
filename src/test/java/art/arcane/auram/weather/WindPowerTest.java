package art.arcane.auram.weather;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WindPowerTest {
    @Test
    public void scalesWithMagnitudeFromCalmToDoublePeak() {
        assertEquals(0, WindPower.multiplier(0, 0), 0);
        assertEquals(1, WindPower.multiplier(0.25f, 0), 0);
        assertEquals(1, WindPower.multiplier(0, -0.25f), 0);
        assertEquals(2, WindPower.multiplier(0.6f, 0.8f), 0);
        assertEquals(2, WindPower.multiplier(1, 1), 0);
    }

    @Test
    public void fallbackSamplesTheWeatherModelsWindAtTheChunkCenter() {
        var model = new WeatherModel(25);
        var climate = new WeatherModel.Climate(0.8f, 0.5f, 1, 0, 0);
        var sample = model.sample(-16, 32, 8000, 152, climate);
        var fallback = model.wind(-15.5, 32.5, 152);
        assertEquals(sample.windX(), fallback.x(), 0);
        assertEquals(sample.windZ(), fallback.z(), 0);
        assertTrue(Math.hypot(fallback.x(), fallback.z()) <= 1.000001);
    }

    @Test
    public void samplesOncePerSecondAndKeepsCalmAfterRounding() {
        long next = WindPower.nextSample(102, -3);
        assertEquals(117, next);
        assertEquals(137, WindPower.nextSample(next, -3));
        assertEquals(0, WindPower.roundPositive(0, 8), 0);
        assertEquals(0.125f, WindPower.roundPositive(0.03f, 8), 0);
        assertEquals(32, WindPower.roundPositive(32, 8), 0);
    }
}
