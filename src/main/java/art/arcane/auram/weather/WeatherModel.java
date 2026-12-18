package art.arcane.auram.weather;

/** Deterministic weather targets. Space is measured in chunks and weather time in seconds. */
final class WeatherModel {
    private final long humiditySeed;
    private final long pressureSeed;
    private final long windSeed;
    private final long gustSeed;
    private final long transportSeed;
    private final boolean twilight;
    private final double spatialFrequency;

    record Climate(float downfall, float warm, float wetFraction, float waterFraction, float oceanFraction) {}
    record Wind(float x, float z) {}
    record Sample(float humidity, float pressure, float windX, float windZ) {
        float precipitation() {
            return WeatherModel.precipitation(humidity, pressure);
        }

        Sample withAnomaly(float humidityChange, float pressureChange, float windXChange, float windZChange) {
            float x = windX + windXChange;
            float z = windZ + windZChange;
            float magnitude = (float) Math.sqrt(x * x + z * z);
            float limiter = magnitude > 1 ? 1 / magnitude : 1;
            return new Sample(unit(humidity + humidityChange), unit(pressure + pressureChange), x * limiter, z * limiter);
        }

        Sample chase(Sample target, float alpha) {
            return new Sample(mix(humidity, target.humidity, alpha), mix(pressure, target.pressure, alpha),
                    mix(windX, target.windX, alpha), mix(windZ, target.windZ, alpha));
        }

        Sample retainForcing(Sample forced, float humidityChange, float pressureChange, float xChange, float zChange) {
            float windStrength = unit((float) Math.hypot(xChange, zChange));
            return new Sample(mix(humidity, forced.humidity, unit(Math.abs(humidityChange))),
                    mix(pressure, forced.pressure, unit(Math.abs(pressureChange))),
                    mix(windX, forced.windX, windStrength), mix(windZ, forced.windZ, windStrength));
        }
    }

    WeatherModel(long dimensionSeed) {
        this(dimensionSeed, false);
    }

    WeatherModel(long dimensionSeed, boolean twilight) {
        this(dimensionSeed, twilight, 1.0);
    }

    WeatherModel(long dimensionSeed, boolean twilight, double spatialFrequency) {
        this.twilight = twilight;
        this.spatialFrequency = spatialFrequency;
        humiditySeed = hash(dimensionSeed ^ 0x208787cd310c139aL);
        pressureSeed = hash(dimensionSeed ^ 0x417469a353a12e06L);
        windSeed = hash(dimensionSeed ^ 0x66a1b1a09b6999aeL);
        gustSeed = hash(dimensionSeed ^ 0x3135354d31b34e8fL);
        transportSeed = hash(dimensionSeed ^ 0x243f6a8885a308d3L);
    }

    @FunctionalInterface
    interface Snapshot {
        Sample at(int x, int z);
    }

    record Transport(float reach, float relaxation, float diffusion) {
        static Transport forPass(double chase, int intervalMillis) {
            // Move up to six chunks per second before the crosswind, with an eight-chunk cap per pass.
            int windMillis = Math.min(intervalMillis, 8_000 / 6);
            float reach = 6.0f * windMillis / 1000.0f;
            // Mix transported air over the time represented by the backtrace.
            return new Transport(reach, alpha(Math.min(chase, 0.15), windMillis), alpha(0.32, intervalMillis));
        }
    }

    Sample transport(Sample local, Sample target, int chunkX, int chunkZ, double weatherSeconds,
                     Transport pass, Snapshot previous) {
        Sample center = previous.at(chunkX, chunkZ);
        if (center == null) return local;

        float strength = unit((float) Math.sqrt(local.windX * local.windX + local.windZ * local.windZ));
        float windWeight = unit(strength * 1.65f);
        // Exchange a little air with immediate neighbors even while the storm is being carried downwind.
        Sample w = sampleOr(previous, chunkX - 1, chunkZ, center);
        Sample e = sampleOr(previous, chunkX + 1, chunkZ, center);
        Sample n = sampleOr(previous, chunkX, chunkZ - 1, center);
        Sample s = sampleOr(previous, chunkX, chunkZ + 1, center);
        float nearbyHumidity = (w.humidity + e.humidity + n.humidity + s.humidity) * 0.25f;
        float nearbyPressure = (w.pressure + e.pressure + n.pressure + s.pressure) * 0.25f;
        float diffusion = pass.diffusion * mix(1.0f, 0.30f, strength);
        if (windWeight == 0.0f) {
            return new Sample(mix(local.humidity, nearbyHumidity, diffusion),
                    mix(local.pressure, nearbyPressure, diffusion), local.windX, local.windZ);
        }

        // Follow the procedural wind's curls, with a small varying crosswind in wet air.
        double x = (chunkX + 0.5) / 15.0 + weatherSeconds / 83.0;
        double z = (chunkZ + 0.5) / 15.0 - weatherSeconds / 109.0;
        float turn = (noise(transportSeed, x, z) - 0.5f) * (0.34f + 0.48f * precipitation(center));
        float halfReach = pass.reach * 0.5f;
        Sample midway = center;
        if (halfReach * strength > 0.5f) {
            midway = sampleLinear(previous, chunkX, chunkZ, -local.windX * halfReach, -local.windZ * halfReach, center);
            float shear = local.windX * midway.windZ - local.windZ * midway.windX;
            turn += 0.72f * Math.max(-0.75f, Math.min(0.75f, shear / Math.max(0.15f, strength * strength)));
        }
        float dx = (turn * local.windZ - local.windX) * pass.reach;
        float dz = (-turn * local.windX - local.windZ) * pass.reach;

        // Follow the stronger flow and spread a share of it along the path on longer sweeps.
        Sample upstream = sampleLinear(previous, chunkX, chunkZ, dx, dz, center);
        float smear = 0.32f * unit((Math.max(Math.abs(dx), Math.abs(dz)) - 2.0f) / 4.0f);
        if (smear > 0.0f) upstream = upstream.chase(midway, smear);
        // Let winds carry moisture inland before it relaxes toward the drier local climate.
        float moistureWeight = unit(strength * 2.15f);
        float moistureRelaxation = upstream.humidity > target.humidity ? pass.relaxation * 0.65f : pass.relaxation;
        float humidity = mix(upstream.humidity, target.humidity, moistureRelaxation);
        float pressure = mix(upstream.pressure, target.pressure, pass.relaxation);
        return new Sample(unit(mix(mix(local.humidity, humidity, moistureWeight), nearbyHumidity, diffusion)),
                unit(mix(mix(local.pressure, pressure, windWeight), nearbyPressure, diffusion)), local.windX, local.windZ);
    }

    private static Sample sampleLinear(Snapshot previous, int x, int z, float dx, float dz, Sample fallback) {
        // Keep the fractional offset separate from the world coordinates at large distances.
        int west = (int) Math.floor(dx);
        int north = (int) Math.floor(dz);
        float fx = dx - west;
        float fz = dz - north;
        west += x;
        north += z;
        Sample nw = sampleOr(previous, west, north, fallback);
        Sample ne = sampleOr(previous, west + 1, north, fallback);
        Sample sw = sampleOr(previous, west, north + 1, fallback);
        Sample se = sampleOr(previous, west + 1, north + 1, fallback);
        return new Sample(bilinear(nw.humidity, ne.humidity, sw.humidity, se.humidity, fx, fz),
                bilinear(nw.pressure, ne.pressure, sw.pressure, se.pressure, fx, fz),
                bilinear(nw.windX, ne.windX, sw.windX, se.windX, fx, fz),
                bilinear(nw.windZ, ne.windZ, sw.windZ, se.windZ, fx, fz));
    }

    private static float bilinear(float nw, float ne, float sw, float se, float fx, float fz) {
        return mix(mix(nw, ne, fx), mix(sw, se, fx), fz);
    }

    private static Sample sampleOr(Snapshot previous, int x, int z, Sample fallback) {
        Sample sample = previous.at(x, z);
        return sample == null ? fallback : sample;
    }

    Sample sample(int chunkX, int chunkZ, long dayTime, double weatherSeconds, Climate climate) {
        double x = chunkX + 0.5;
        double z = chunkZ + 0.5;
        // 8000 is early afternoon and 20000 is late evening.
        double day = (Math.floorMod(dayTime, 24000L) - 8000.0) * (Math.PI / 12000.0);
        float evening = (float) ((1 - Math.cos(day)) * 0.5);

        float pressure = pressure(x, z, weatherSeconds);

        double humidityTime = weatherSeconds * 1.5;
        float humidityBase = noise(humiditySeed, x / 27 + humidityTime / 720, z / 27 - humidityTime / 940);
        float humidityFine = noise(humiditySeed ^ 0x632ae584L, x / 12 - humidityTime / 280, z / 12 + humidityTime / 390);
        float humidityNoise = mix(humidityBase, humidityFine, 0.38f) - 0.5f;
        float downfall = unit(climate.downfall);
        float wetness = (float) Math.sqrt(downfall) * unit(climate.wetFraction);
        float lower = mix(0.025f, 0.30f, downfall);
        float upper = mix(0.15f, 0.99f, wetness);
        lower = Math.min(lower, upper);
        float dailyHumidity = mix(0.34f, 0.88f, evening);
        float fluctuation = mix(0.82f, 1.65f, downfall) * mix(1.40f, 1.00f, evening);
        // Moist air can build as a low passes, even during the part of the day that is usually dry.
        float frontMoisture = 0.25f * wetness * fade(unit((0.48f - pressure) / 0.38f));
        float humidity = mix(lower, upper, unit(dailyHumidity + humidityNoise * fluctuation + frontMoisture));
        float oceanMoisture = mix(0.18f, 0.25f, unit((climate.warm - 0.45f) / 0.40f));
        humidity = unit(humidity + 0.055f * climate.waterFraction + oceanMoisture * climate.oceanFraction);
        if (twilight) humidity *= 0.85f;

        Wind wind = wind(x, z, weatherSeconds);
        return new Sample(humidity, pressure, wind.x(), wind.z());
    }

    Sample drySample(int chunkX, int chunkZ, double weatherSeconds) {
        double x = chunkX + 0.5;
        double z = chunkZ + 0.5;
        Wind wind = wind(x, z, weatherSeconds);
        return new Sample(0f, 1f - pressure(x, z, weatherSeconds), wind.x(), wind.z());
    }

    static float haboob(Sample sample) {
        float wind = (float) Math.hypot(sample.windX(), sample.windZ());
        float highPressure = fade(unit((sample.pressure() - 0.56f) / 0.30f));
        float highWind = fade(unit((wind - 0.43f) / 0.39f));
        return highPressure * highWind;
    }

    private float pressure(double x, double z, double weatherSeconds) {
        x *= spatialFrequency;
        z *= spatialFrequency;
        double pressureTime = weatherSeconds * 2;
        double px = pressureTime / 1900;
        double pz = pressureTime / 2600;
        float pressureBase = noise(pressureSeed, x / 40 + px, z / 40 + pz);
        float pressureFine = noise(pressureSeed ^ 0x581b7a3bL, x / 12 + px * 2.5, z / 12 + pz * 2.5);
        // Keep broad low-pressure cores deep enough to survive wind transport and diffusion.
        float pressureField = mix(pressureBase, pressureFine, 0.20f);
        float pressure = mix(pressureField, fade(unit((pressureField - 0.15f) / 0.70f)), 0.70f);
        // Widen the shoulders of lows while keeping gradients in their centers.
        pressure -= 1.05f * pressure * pressure * (1.0f - pressure);
        return pressure;
    }

    Wind wind(double x, double z, double weatherSeconds) {
        x *= spatialFrequency;
        z *= spatialFrequency;
        double windTime = weatherSeconds * 3;
        // Widen Twilight's wind bands and gusts without weakening them or changing their timing.
        double windWavelength = twilight ? 48.0 / 0.75 : 48.0;
        double wx = x / windWavelength + windTime / 680;
        double wz = z / windWavelength - windTime / 1050;
        float curlX = (ridge(wx, wz + 0.035) - ridge(wx, wz - 0.035)) * 4.7f;
        float curlZ = (ridge(wx - 0.035, wz) - ridge(wx + 0.035, wz)) * 4.7f;
        float gustBand = noise(gustSeed, wx * 3.2, wz * 3.2);
        float gust = unit((gustBand - 0.53f) * 4)
                * noise(gustSeed ^ 0x364a27c1L, wx * 2 + windTime / 31, wz * 2 - windTime / 48);
        float scale = 0.63f + gust * 1.5f;
        float windX = curlX * scale;
        float windZ = curlZ * scale;
        float magnitude = (float) Math.sqrt(windX * windX + windZ * windZ);
        float limiter = magnitude > 1 ? 1 / magnitude : 1;
        return new Wind(windX * limiter, windZ * limiter);
    }

    private float ridge(double x, double z) {
        double warpedX = x + 1.1 * (noise(windSeed, x * 0.78, z * 0.78) - 0.5);
        double warpedZ = z + 1.1 * (noise(windSeed ^ 0x34df2fb4L, x * 0.78, z * 0.78) - 0.5);
        double phase = noise(windSeed ^ 0x234a532cL, warpedX, warpedZ) * (Math.PI * 3.75);
        return (float) (Math.cos(phase) * 0.5 + 0.5);
    }

    float precipitation(Sample sample) {
        float intensity = sample.precipitation();
        return twilight ? intensity * (float) Math.sqrt(intensity) : intensity;
    }

    static float precipitation(float humidity, float pressure) {
        // Moderate lows can bring showers when enough moisture is present.
        float lowPressure = unit(2.10f * (1.0f - pressure));
        float moisture = humidity * lowPressure;
        float cutoff = 0.20f;
        return unit((moisture * moisture - cutoff) / (1.0f - cutoff));
    }

    static float alpha(double chasePerSecond, long intervalMillis) {
        return (float) -Math.expm1(Math.log1p(-chasePerSecond) * intervalMillis / 1000);
    }

    private static float noise(long seed, double x, double z) {
        int xi = (int) Math.floor(x);
        int zi = (int) Math.floor(z);
        float fx = fade((float) (x - xi));
        float fz = fade((float) (z - zi));
        return mix(mix(lattice(seed, xi, zi), lattice(seed, xi + 1, zi), fx),
                mix(lattice(seed, xi, zi + 1), lattice(seed, xi + 1, zi + 1), fx), fz);
    }

    private static float lattice(long seed, int x, int z) {
        return (hash(seed ^ (0x9e3779b97f4a7c15L * x) ^ (0x94d049bb133111ebL * z)) >>> 40) * 0x1.0p-24f;
    }

    private static long hash(long value) {
        value = (value ^ value >>> 30) * 0xbf58476d1ce4e5b9L;
        value = (value ^ value >>> 27) * 0x94d049bb133111ebL;
        return value ^ value >>> 31;
    }

    private static float fade(float value) {
        return value * value * value * (value * (value * 6 - 15) + 10);
    }

    private static float mix(float first, float second, float weight) {
        return first + (second - first) * weight;
    }

    private static float unit(float value) {
        return Math.max(0, Math.min(value, 1));
    }
}
