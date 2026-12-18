package art.arcane.auram.weather;

/** Chunk-source encoding and block-space falloff shared by the radar and the shader atlas. */
public final class FluxVisual {
    private static final float REACH = 8f;

    private FluxVisual() {}

    public static int encode(int strength, int weather) {
        if (strength == 0) return 0;
        int x = WeatherCellEncoding.valid(weather) ? Math.round(127f * WeatherCellEncoding.windX(weather)) + 128 : 128;
        int z = WeatherCellEncoding.valid(weather) ? Math.round(127f * WeatherCellEncoding.windZ(weather)) + 128 : 128;
        return strength | (x << 8) | (z << 16);
    }

    public static float sample(int source, float fromCenterX, float fromCenterZ) {
        float strength = (source & 255) / 255f;
        if (strength == 0f) return 0f;
        float x = Math.copySign(Math.max(Math.abs(fromCenterX) - 8f, 0f), fromCenterX);
        float z = Math.copySign(Math.max(Math.abs(fromCenterZ) - 8f, 0f), fromCenterZ);
        float distance = (float) Math.sqrt(x * x + z * z);
        if (distance == 0f) return strength;
        if (distance >= REACH) return 0f;
        float windX = ((source >>> 8 & 255) - 128) / 127f;
        float windZ = ((source >>> 16 & 255) - 128) / 127f;
        float wind = Math.min(1f, (float) Math.sqrt(windX * windX + windZ * windZ));
        float downwind = (x * windX + z * windZ) / distance;
        float shelter = Math.max(0f, Math.min(1f, 0.5f * (wind - downwind)));
        float t = Math.min(1f, distance / (REACH * (1f - 0.45f * shelter)));
        return strength * (1f - t * t * (3f - 2f * t));
    }
}
