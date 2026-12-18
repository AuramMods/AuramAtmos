package art.arcane.auram.weather;

record WeatherAnomaly(int x, int z, int radius, long expiresAt, float humidity, float pressure,
                     float windX, float windZ) {
    float weight(int chunkX, int chunkZ, long gameTime) {
        if (gameTime >= expiresAt) return 0;
        int dx = Math.abs(x - chunkX);
        int dz = Math.abs(z - chunkZ);
        int feather = Math.max(2, Math.min(8, (radius + 3) / 4));
        int outer = radius + feather;
        if (dx >= outer || dz >= outer) return 0;
        int distanceSquared = dx * dx + dz * dz;
        int outerSquared = outer * outer;
        if (distanceSquared >= outerSquared) return 0;
        int inner = Math.max(0, radius - feather);
        int innerSquared = inner * inner;
        if (distanceSquared <= innerSquared) return 1;
        float t = (float) (outerSquared - distanceSquared) / (outerSquared - innerSquared);
        return t * t * (3 - 2 * t);
    }
}
