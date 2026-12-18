package art.arcane.auram.weather.client;

import net.minecraft.world.phys.Vec3;

final class AtmosphereMix {
    static final double THUNDER_RANGE = 1000;
    static final double CLOSE_THUNDER = 360;
    static final double SURFACE_MUFFLE_DEPTH = 20;
    static final double THUNDER_DEPTH = 50;
    private static final double THUNDER_PAN_RANGE = 24;
    private static final double THUNDER_FALLOFF_START = 300;
    private static final float DISTANT_THUNDER_GAIN = 1.2f;

    record Acoustics(float highFrequencies, float reverb) {
        static final Acoustics CLEAR = new Acoustics(1f, 0f);

        Acoustics approach(Acoustics target, float amount) {
            return new Acoustics(step(highFrequencies, target.highFrequencies, amount),
                    step(reverb, target.reverb, amount));
        }

        private static float step(float value, float goal, float amount) {
            return Math.abs(goal - value) < 0.002f ? goal : lerp(value, goal, amount);
        }
    }

    record Voice(float gain, Acoustics acoustics) {
        static final Voice SILENT = new Voice(0f, Acoustics.CLEAR);
    }

    enum Wind {
        MEDIUM, HIGH, SNOW
    }

    record RainMix(Voice subtle, Voice heavy, Voice inside, Voice airborne) {
        static final RainMix SILENT = new RainMix(Voice.SILENT, Voice.SILENT, Voice.SILENT, Voice.SILENT);
    }
    record WindMix(Wind track, Voice voice) {}
    record ThunderPlan(boolean close, long travelNanos) {}

    private AtmosphereMix() {}

    static double distance(double sourceX, double sourceZ, double listenerX, double listenerZ) {
        return Math.hypot(sourceX - listenerX, sourceZ - listenerZ);
    }

    static Vec3 thunderPanPosition(double sourceX, double sourceZ, Vec3 listener) {
        double deltaX = sourceX - listener.x;
        double deltaZ = sourceZ - listener.z;
        double horizontal = Math.hypot(deltaX, deltaZ);
        double scale = horizontal > THUNDER_PAN_RANGE ? THUNDER_PAN_RANGE / horizontal : 1d;
        return new Vec3(listener.x + deltaX * scale, listener.y, listener.z + deltaZ * scale);
    }

    static long propagationNanos(double horizontalDistance) {
        return Math.round(horizontalDistance * 1_000_000_000d / 343d);
    }

    static ThunderPlan planThunder(double horizontalDistance) {
        return horizontalDistance > THUNDER_RANGE ? null
                : new ThunderPlan(horizontalDistance < CLOSE_THUNDER, propagationNanos(horizontalDistance));
    }

    static Voice thunder(double distance, float cover, double depth, float strength, boolean distantRecording) {
        if (distance > THUNDER_RANGE || (cover >= 1f && depth > THUNDER_DEPTH)) return Voice.SILENT;
        float near = unit(distance / THUNDER_FALLOFF_START);
        float far = unit((distance - THUNDER_FALLOFF_START) / (THUNDER_RANGE - THUNDER_FALLOFF_START));
        float underground = unit(depth / THUNDER_DEPTH);
        float gain = lerp(0.93f, 0.58f, near) * lerp(1f, 0.10f, far);
        float cutoff = lerp(1f, 0.78f, near) * lerp(1f, 0.09f, far);
        gain *= lerp(1f, depth > THUNDER_DEPTH ? 0f : lerp(0.72f, 0.06f, underground), cover);
        cutoff *= lerp(1f, lerp(0.43f, 0.05f, underground), cover);
        float recordingGain = distantRecording ? DISTANT_THUNDER_GAIN : 1f;
        return new Voice(gain * lerp(0.62f, 1f, strength) * recordingGain,
                new Acoustics(cutoff, lerp(0.10f, 0.81f, far) + 0.11f * cover));
    }

    static Voice stormBed(float cover, double depth, float storm) {
        if (cover >= 1f && depth > THUNDER_DEPTH) return Voice.SILENT;
        var acoustic = thunder(650, cover, depth, 1f, false).acoustics();
        float coverGain = lerp(1f, depth > THUNDER_DEPTH ? 0f : lerp(0.58f, 0.025f, unit(depth / THUNDER_DEPTH)), cover);
        return new Voice(0.25f * coverGain * storm, acoustic);
    }

    static RainMix rain(float precipitation, WeatherShelter shelter, boolean aboveRain) {
        if (aboveRain || precipitation <= 0.2f) return RainMix.SILENT;
        float onset = smoothstep((precipitation - 0.2f) / 0.04f);
        float heavyMix = smoothstep((precipitation - 0.5f) / 0.05f);
        float subtleGain = onset * lerp(0.17f, 0.41f, unit((precipitation - 0.2f) / 0.3f));
        float heavyGain = lerp(0.48f, 0.8f, unit((precipitation - 0.5f) / 0.5f));
        float cover = shelter.cover();
        float open = 1f - cover;
        var outdoors = new Acoustics(lerp(0.18f, 1f, open * open), 0.29f * cover);
        var subtle = new Voice(subtleGain * (1f - heavyMix) * shelter.subtleGround(), outdoors);
        var heavy = new Voice(0.5f * heavyGain * heavyMix * shelter.heavyGround(), outdoors);
        var inside = new Voice(lerp(subtleGain, heavyGain, heavyMix) * 0.95f * shelter.indoorRain(),
                new Acoustics(lerp(0.36f, 0.86f, cover), lerp(0.30f, 0.18f, cover)));
        float airGain = 0.2f * heavyMix * shelter.heavyAir() * open * open;
        return new RainMix(subtle, heavy, inside, new Voice(airGain, Acoustics.CLEAR));
    }

    static WindMix wind(boolean atum, float windSpeed, float dust, float snow, double height,
                        float cover, double depth) {
        float strength = unit(Math.max((windSpeed - 0.34f) / 0.58f, (dust - 0.25f) / 0.6f));
        Wind track = Wind.MEDIUM;
        float gain = strength * 0.58f;
        if (atum && dust >= 0.86f) {
            track = Wind.HIGH;
            gain = strength * 0.5f;
        } else if (snow > 0.18f && windSpeed > 0.44f && height >= 115d) {
            track = Wind.SNOW;
        }
        var acoustics = new Acoustics(lerp(1f, 0.27f, cover), cover * 0.22f);
        gain *= lerp(1f, 0.36f * (1f - unit(depth / SURFACE_MUFFLE_DEPTH)), cover);
        return new WindMix(track, new Voice(gain, acoustics));
    }

    static float unit(double value) {
        return (float) Math.max(0d, Math.min(1d, value));
    }

    static float smoothstep(double value) {
        float blend = unit(value);
        return blend * blend * (3f - 2f * blend);
    }

    private static float lerp(float first, float last, float amount) {
        return first + (last - first) * amount;
    }
}
