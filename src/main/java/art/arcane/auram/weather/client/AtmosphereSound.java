package art.arcane.auram.weather.client;

import art.arcane.auram.atmos.AuramAtmos;
import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

final class AtmosphereSound extends AbstractTickableSoundInstance {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final float MIX_STEP = 0.12f;
    private static final int RAIN_FADE_TICKS = 40;

    enum Track {
        DISTANT_THUNDER, THUNDER, STORM_BED, RAIN_HEAVY, RAIN_SUBTLE, RAIN_INSIDE,
        WIND_MEDIUM, WIND_HIGH, SNOW_WIND, EVIL, DARK_FOREST, FOREST, FOREST_NIGHT, SHORE,
        VANILLA_RAIN(RainAudio.RAIN);

        final ResourceLocation id;

        Track() {
            id = ResourceLocation.fromNamespaceAndPath(AuramAtmos.NAMESPACE, "atmosphere." + name().toLowerCase(Locale.ROOT));
        }

        Track(ResourceLocation id) {
            this.id = id;
        }
    }

    final Track track;
    private final boolean directional;
    private final double offset;
    private Vec3 position;
    private float targetGain;
    private int fadeTicks = -1;
    private volatile AtmosphereMix.Acoustics acoustics;
    private AtmosphereMix.Acoustics targetAcoustics;
    private volatile boolean failed;
    private volatile boolean started;
    private AtmosphereStream decoder;
    private boolean cancelled;

    AtmosphereSound(Track track, SoundSource source, boolean ambient, boolean directional,
                    Vec3 position, AtmosphereMix.Voice voice) {
        super(SoundEvent.createVariableRangeEvent(track.id), source, SoundInstance.createUnseededRandom());
        this.track = track;
        this.directional = directional;
        this.looping = ambient;
        this.relative = !directional;
        this.attenuation = Attenuation.NONE;
        this.offset = ambient ? random.nextDouble() * 0.98 : 0d;
        this.position = position;
        this.x = position.x;
        this.y = position.y;
        this.z = position.z;
        this.volume = ambient ? 0f : voice.gain();
        this.started = !ambient;
        this.targetGain = voice.gain();
        this.acoustics = voice.acoustics();
        this.targetAcoustics = voice.acoustics();
    }

    void mix(Vec3 position, AtmosphereMix.Voice voice) {
        this.position = position;
        targetGain = voice.gain();
        targetAcoustics = voice.acoustics();
        fadeTicks = -1;
    }

    void fadeOut() {
        targetGain = 0f;
        if (fadeTicks < 0) {
            fadeTicks = switch (track) {
                case RAIN_SUBTLE, RAIN_HEAVY, RAIN_INSIDE, VANILLA_RAIN -> RAIN_FADE_TICKS;
                default -> 0;
            };
        }
    }

    AtmosphereMix.Acoustics acoustics() {
        return acoustics;
    }

    float gain() {
        return targetGain;
    }

    void startFade() {
        started = true;
    }

    @Override
    public void tick() {
        if (started) volume += (targetGain - volume) * MIX_STEP;
        var current = acoustics;
        if (!current.equals(targetAcoustics)) acoustics = current.approach(targetAcoustics, MIX_STEP);
        x += (position.x - x) * 0.24d;
        y += (position.y - y) * 0.24d;
        z += (position.z - z) * 0.24d;
        if (fadeTicks > 0) fadeTicks--;
        if (failed || (fadeTicks == 0 && volume < 0.003f)) halt();
    }

    @Override
    public boolean canStartSilent() {
        return true;
    }

    @Override
    public WeighedSoundEvents resolve(SoundManager manager) {
        var event = super.resolve(manager);
        if (track == Track.VANILLA_RAIN && sound != SoundManager.EMPTY_SOUND
                && sound != SoundManager.INTENTIONALLY_EMPTY_SOUND && !sound.shouldStream()) {
            sound = new Sound(sound.getLocation().toString(), sound.getVolume(), sound.getPitch(), sound.getWeight(),
                    sound.getType(), true, sound.shouldPreload(), sound.getAttenuationDistance());
        }
        return event;
    }

    @Override
    public CompletableFuture<AudioStream> getStream(SoundBufferLibrary library, Sound sound, boolean loop) {
        var resources = Minecraft.getInstance().getResourceManager();
        return CompletableFuture.supplyAsync(() -> {
            try (var input = resources.open(sound.getPath())) {
                if (track == Track.VANILLA_RAIN) return RainLoopStream.open(input, offset);
                var stream = AtmosphereStream.open(input, this, directional, loop, offset);
                synchronized (this) {
                    if (cancelled) stream.close();
                    else decoder = stream;
                }
                return stream;
            } catch (IOException | RuntimeException exception) {
                failed = true;
                LOGGER.warn("Could not load atmosphere audio {}", sound.getPath(), exception);
                throw new java.util.concurrent.CompletionException(exception);
            }
        }, Util.backgroundExecutor());
    }

    synchronized void halt() {
        stop();
        cancelled = true;
        if (decoder == null) return;
        try {
            decoder.close();
        } catch (IOException exception) {
            LOGGER.warn("Could not remove atmosphere audio cache file", exception);
        } finally {
            decoder = null;
        }
    }
}
