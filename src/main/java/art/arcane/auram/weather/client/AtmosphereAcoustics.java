package art.arcane.auram.weather.client;

import java.util.concurrent.ConcurrentHashMap;

public final class AtmosphereAcoustics {
    @FunctionalInterface
    public interface Environment {
        void set(int source, float wetNear, float wetRoom, float wetHall, float wetFar,
                 float nearCutoff, float roomCutoff, float hallCutoff, float farCutoff, float cutoff, float gain);
    }

    private static final ConcurrentHashMap<Integer, AtmosphereAcoustics> SOURCES = new ConcurrentHashMap<>();
    private static volatile Environment environment;
    private final AtmosphereStream stream;
    private AtmosphereMix.Acoustics applied;

    private AtmosphereAcoustics(AtmosphereStream stream) {
        this.stream = stream;
    }

    public static void backend(Environment backend) {
        environment = backend;
    }

    public static void bind(int source, AtmosphereStream stream) {
        var acoustics = new AtmosphereAcoustics(stream);
        SOURCES.put(source, acoustics);
        acoustics.apply(source);
    }

    public static void unbind(int source) {
        SOURCES.remove(source);
    }

    public static boolean owns(int source) {
        return SOURCES.containsKey(source);
    }

    public static void update(int source) {
        var acoustics = SOURCES.get(source);
        if (acoustics != null) acoustics.apply(source);
    }

    private void apply(int source) {
        var backend = environment;
        if (backend == null) return;
        var target = stream.acoustics();
        if (target.equals(applied)) return;
        applied = target;
        float wet = target.reverb();
        float cutoff = target.highFrequencies();
        float wetCutoff = 0.3f + cutoff * 0.55f;
        backend.set(source, wet * 0.12f, wet * 0.28f, wet * 0.64f, wet,
                wetCutoff, wetCutoff, wetCutoff, wetCutoff, cutoff, 1f);
    }
}
