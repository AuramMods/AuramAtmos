package art.arcane.auram.weather;

import org.junit.Test;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertEquals;

public class WeatherSpeedTest {
    @Test
    public void acceleratesNoiseAndPassesThenResumesFromTheAdvancedPhase() {
        long start = SECONDS.toNanos(100);
        long halfway = start + SECONDS.toNanos(15);
        long end = start + SECONDS.toNanos(30);
        var speed = WeatherSpeed.NORMAL.change(2, 30, start);

        assertEquals(100, speed.weatherSeconds(2_000, start), 0);
        assertEquals(130, speed.weatherSeconds(2_300, halfway), 0);
        assertEquals(500, speed.intervalMillis(1_000, halfway));
        assertEquals(160, speed.weatherSeconds(2_600, end), 0);
        assertEquals(1_000, speed.intervalMillis(1_000, end));
        assertEquals(161, speed.weatherSeconds(2_620, end + SECONDS.toNanos(1)), 0);
    }

    @Test
    public void replacingAnActiveBoostRetainsItsElapsedWeatherTime() {
        long start = SECONDS.toNanos(100);
        long replacedAt = start + SECONDS.toNanos(5);
        var original = WeatherSpeed.NORMAL.change(2, 30, start);
        var faster = original.change(10, 30, replacedAt);

        assertEquals(original.weatherSeconds(2_100, replacedAt), faster.weatherSeconds(2_100, replacedAt), 0);
        assertEquals(25, faster.intervalMillis(250, replacedAt));
        long oneSecondLater = replacedAt + SECONDS.toNanos(1);
        assertEquals(120, faster.weatherSeconds(2_120, oneSecondLater), 0);
        var normal = faster.change(1, 30, oneSecondLater);
        assertEquals(250, normal.intervalMillis(250, oneSecondLater));
        assertEquals(121, normal.weatherSeconds(2_140, oneSecondLater + SECONDS.toNanos(1)), 0);
    }
}
