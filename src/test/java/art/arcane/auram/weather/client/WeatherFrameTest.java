package art.arcane.auram.weather.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WeatherFrameTest {
    @Test
    public void glassOnlyGetsWetAboveHalfLocalRain() {
        var rain = new float[WeatherClient.CELL_STRIDE];
        rain[WeatherClient.RAIN] = 1f;
        var forming = new WeatherClient.Frame(0, 0, new float[rain.length], 0, 1, false, rain, new int[0], null, null);
        assertFalse(WeatherClient.sample(forming, 0, 0.01f).rainOnGlass());
        assertFalse(WeatherClient.sample(forming, 0, 0.5f).rainOnGlass());
        assertTrue(WeatherClient.sample(forming, 0, Math.nextUp(0.5f)).rainOnGlass());
        assertEquals(0f, WeatherClient.sample(forming, 0, 1f).dust(), 0f);
    }

    @Test
    public void glassUsesHaboobStrengthWithoutTurningItIntoRain() {
        var storm = new float[WeatherClient.CELL_STRIDE];
        storm[WeatherClient.RAIN] = 1f;
        var weather = WeatherClient.sample(dustFrame(10, new float[storm.length], storm), 0, 14);
        assertEquals(0.75f, weather.dust(), 0f);
        assertFalse(weather.rainOnGlass());
        assertEquals(0f, weather.snow(), 0f);
    }

    @Test
    public void rainAndSnowKeepTheirTotalWhenTheTileReceivesAnUpdateMidBlend() {
        int saturated = (1 << 31) | (63 << 24) | (63 << 18);
        float[] rain = new float[WeatherClient.CELL_STRIDE];
        float[] snow = new float[WeatherClient.CELL_STRIDE];
        WeatherClient.decodeCell(saturated, rain, 0);
        WeatherClient.decodeCell(saturated | (1 << 30), snow, 0);
        assertEquals(1.0f, rain[WeatherClient.RAIN], 0.0f);
        assertEquals(0.0f, rain[WeatherClient.SNOW], 0.0f);
        assertEquals(0.0f, snow[WeatherClient.RAIN], 0.0f);
        assertEquals(1.0f, snow[WeatherClient.SNOW], 0.0f);

        var changing = new WeatherClient.Frame(0, 0, rain, 10, 2, false, snow, new int[0], null, null);
        float[] rebased = new float[WeatherClient.CELL_STRIDE];
        changing.copyAt(11, rebased);
        assertEquals(0.5f, rebased[WeatherClient.RAIN], 0.0f);
        assertEquals(0.5f, rebased[WeatherClient.SNOW], 0.0f);
        assertEquals(1.0f, changing.precipitation(0, 11), 0.0f);
        assertFalse(WeatherClient.sample(changing, 0, 11).rainOnGlass());
        assertEquals(0.5f, WeatherClient.sample(changing, 0, 11).snow(), 0f);
        assertEquals(1.0f, changing.fraction(12), 0.0f);
        assertEquals(0.0f, changing.dustHalfLifeRate(), 0.0f);
        var next = new WeatherClient.Frame(0, 0, rebased, 11, 2, false, rain, new int[0], null, null);
        assertEquals(1.0f, next.precipitation(0, 12), 0.0f);
    }

    @Test
    public void dustKeepsMovingAfterTheNominalUpdateInterval() {
        var frame = dustFrame(10, new float[]{0, 0}, new float[]{1, -1});
        assertEquals(0.0f, frame.fraction(9), 0.0f);
        assertEquals(0.5f, frame.dustHalfLifeRate(), 0.0f);
        assertEquals(0.2928932f, frame.fraction(11), 1e-6f);
        assertEquals(0.5f, frame.fraction(12), 0.0f);
        assertEquals(0.75f, frame.fraction(14), 0.0f);
        assertTrue(frame.fraction(15) - frame.fraction(14) < frame.fraction(11) - frame.fraction(10));
    }

    @Test
    public void lateDustUpdateStartsAtTheDisplayedFieldAndFadesOut() {
        var forming = dustFrame(10, new float[WeatherClient.CELL_STRIDE], new float[]{1, -1, 0, 1, 0.5f, 0});
        float[] displayed = new float[WeatherClient.CELL_STRIDE];
        forming.copyAt(14, displayed);

        var clearing = dustFrame(14, displayed, new float[WeatherClient.CELL_STRIDE]);
        float[] sampled = new float[WeatherClient.CELL_STRIDE];
        clearing.copyAt(14, sampled);
        for (int channel = 0; channel < sampled.length; channel++) {
            assertEquals(displayed[channel], sampled[channel], 0.0f);
        }
        clearing.copyAt(16, sampled);
        assertEquals(-0.375f, sampled[1], 0.0f);
        assertEquals(0.375f, sampled[WeatherClient.RAIN], 0.0f);
        assertEquals(0.1875f, sampled[WeatherClient.PRESSURE], 0.0f);
        clearing.copyAt(28, sampled);
        assertTrue(sampled[WeatherClient.RAIN] < 0.01f);
    }

    private static WeatherClient.Frame dustFrame(float arrived, float[] previous, float[] values) {
        return new WeatherClient.Frame(0, 0, previous, arrived, 1, true, values, new int[0], null, null);
    }
}
