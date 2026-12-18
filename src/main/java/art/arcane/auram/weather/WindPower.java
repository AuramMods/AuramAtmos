package art.arcane.auram.weather;

public final class WindPower {
    public static final float UNAVAILABLE = -1;
    public static final String SYNC_KEY = "auram:wind_power";
    private static final int SAMPLE_TICKS = 20;

    private WindPower() {}

    static float multiplier(float windX, float windZ) {
        double strength = Math.min(1, Math.hypot(windX, windZ));
        // Weak steady wind contributes useful power while calm and peak keep their exact endpoints.
        return (float) (2 * Math.sqrt(strength));
    }

    public static long nextSample(long now, int positionHash) {
        return now + 1 + Math.floorMod(positionHash - now - 1, SAMPLE_TICKS);
    }

    public static float roundPositive(float value, int stepsPerUnit) {
        return value > 0 ? Math.max(1, Math.round(value * stepsPerUnit)) / (float) stepsPerUnit : value;
    }
}
