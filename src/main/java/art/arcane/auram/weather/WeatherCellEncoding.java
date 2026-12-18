package art.arcane.auram.weather;

public final class WeatherCellEncoding {
    private static final int MASK = 63;
    private static final int VALID = 1 << 31;
    private static final int SNOW = 1 << 30;

    private WeatherCellEncoding() {}

    static int encode(WeatherSimulation.Cell cell) {
        return cell == null ? 0 : encode(cell, Math.max(cell.precipitation(), cell.haboob()));
    }

    static int encode(WeatherSimulation.Cell cell, float weatherStrength) {
        if (cell == null) {
            return 0;
        }
        var sample = cell.sample();
        return VALID | (cell.snow() ? SNOW : 0)
                | (packedUnit(weatherStrength) << 24)
                | (packedUnit(sample.humidity()) << 18)
                | (packedUnit(sample.pressure()) << 12)
                | (packedWind(sample.windZ()) << 6)
                | packedWind(sample.windX());
    }

    private static int packedUnit(float value) {
        return Math.round(value * MASK);
    }

    static int encodeWind(WeatherModel.Wind wind) {
        return VALID | (packedWind(wind.z()) << 6) | packedWind(wind.x());
    }

    private static int packedWind(float value) {
        return Math.round(value * 31) + 31;
    }

    public static boolean valid(int cell) {
        return (cell & VALID) != 0;
    }

    public static boolean snow(int cell) {
        return (cell & SNOW) != 0;
    }

    public static float windX(int cell) {
        return ((cell & MASK) - 31) / 31f;
    }

    public static float windZ(int cell) {
        return (((cell >>> 6) & MASK) - 31) / 31f;
    }

    public static float pressure(int cell) {
        return ((cell >>> 12) & MASK) / (float) MASK;
    }

    public static float humidity(int cell) {
        return ((cell >>> 18) & MASK) / (float) MASK;
    }

    public static float haboob(int cell) {
        return eventStrength(cell);
    }

    public static float precipitation(int cell) {
        return eventStrength(cell);
    }

    private static float eventStrength(int cell) {
        return ((cell >>> 24) & MASK) / (float) MASK;
    }
}
