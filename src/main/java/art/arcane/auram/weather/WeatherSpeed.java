package art.arcane.auram.weather;

import java.util.concurrent.TimeUnit;

/** A timed rate change plus the weather time accumulated by earlier boosts. */
record WeatherSpeed(float factor, long started, long duration, double offset) {
    static final WeatherSpeed NORMAL = new WeatherSpeed(1, 0, 0, 0);

    WeatherSpeed change(float factor, int seconds, long now) {
        return new WeatherSpeed(factor, now, TimeUnit.SECONDS.toNanos(seconds), offsetAt(now));
    }

    float multiplier(long now) {
        return now - started < duration ? factor : 1;
    }

    int intervalMillis(int normalMillis, long now) {
        return Math.round(normalMillis / multiplier(now));
    }

    double weatherSeconds(long gameTime, long now) {
        return gameTime / 20.0 + offsetAt(now);
    }

    private double offsetAt(long now) {
        long elapsed = Math.max(0L, Math.min(now - started, duration));
        return offset + (factor - 1) * (elapsed / 1_000_000_000.0);
    }
}
