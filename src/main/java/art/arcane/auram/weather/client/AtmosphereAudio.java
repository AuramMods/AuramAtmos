package art.arcane.auram.weather.client;

import art.arcane.auram.atmos.client.AtmosClient;
import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.weather.StormFlash;
import art.arcane.auram.weather.WeatherNetwork;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.sound.PlaySoundEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.OptionalInt;
import java.util.PriorityQueue;
import java.util.Set;

import static art.arcane.auram.weather.client.AtmosphereMix.*;
import static art.arcane.auram.weather.client.AtmosphereSound.Track;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT)
public final class AtmosphereAudio {
    private static final ResourceLocation MIDNIGHT = ResourceLocation.fromNamespaceAndPath("midnight", "the_midnight");
    private static final Set<String> FOREST_BEDS = Set.of("biome.forest", "biome.forest.deep", "biome.forest.pine",
            "biome.crickets", "biome.crickets.deep");
    private static final Set<String> SHORE_BEDS = Set.of("biome.beach", "biome.ocean");
    private static final Set<String> WIND_BEDS = Set.of("biome.wind", "biome.wind.arctic", "biome.wind.desert",
            "biome.wind.hills", "biome.wind.mountains");
    private static final int MIX_INTERVAL = 5;
    private static final int STORM_SCAN_INTERVAL = 20;
    private static final int MAX_ACTIVE_THUNDER = 3;
    private static final int STORM_STEP = 64;
    private static final Layer SUBTLE_RAIN = new Layer(SoundSource.WEATHER, false);
    private static final Layer HEAVY_RAIN = new Layer(SoundSource.WEATHER, false);
    private static final Layer INSIDE_RAIN = new Layer(SoundSource.WEATHER, false);
    private static final Layer AIRBORNE_RAIN = new Layer(SoundSource.WEATHER, false);
    private static final Layer WIND = new Layer(SoundSource.WEATHER, false);
    private static final Layer BIOME = new Layer(SoundSource.AMBIENT, false);
    private static final Layer STORM_FIRST = new Layer(SoundSource.WEATHER, true);
    private static final Layer STORM_SECOND = new Layer(SoundSource.WEATHER, true);
    private static final Layer[] LAYERS = {SUBTLE_RAIN, HEAVY_RAIN, INSIDE_RAIN, AIRBORNE_RAIN,
            WIND, BIOME, STORM_FIRST, STORM_SECOND};
    private static final PriorityQueue<PendingThunder> PENDING = new PriorityQueue<>(
            Comparator.comparingLong(PendingThunder::arrives));
    private static final ArrayList<PlayingThunder> THUNDER = new ArrayList<>();
    private static ClientLevel world;
    private static StormPair stormSources;
    private static int tick;
    private static boolean muted;
    private static WeatherShelter currentShelter = WeatherShelter.UNAVAILABLE;

    private record Ear(Vec3 position, BlockPos block, WeatherShelter shelter) {}
    private record PendingThunder(StormFlash flash, Track track, long arrives) {}
    private record PlayingThunder(StormFlash flash, AtmosphereSound sound) {}
    private record StormSource(int blockX, int blockZ, float strength, float score) {
        Vec3 position(Ear ear) {
            return new Vec3(blockX, ear.position().y, blockZ);
        }
    }
    private record StormPair(StormSource first, StormSource second) {}

    private AtmosphereAudio() {}

    @SubscribeEvent
    public static void flash(StormFlash.Received event) {
        if (muted) return;
        var client = Minecraft.getInstance();
        var level = client.level;
        var camera = client.gameRenderer.getMainCamera();
        if (level == null || !camera.isInitialized()) return;
        var flash = event.flash();
        if (!level.dimension().location().equals(flash.dimension())) return;
        var location = camera.getPosition();
        double range = distance(flash.blockX(), flash.blockZ(), location.x, location.z);
        var plan = planThunder(range);
        if (plan == null) return;
        Track track = plan.close() ? Track.THUNDER : Track.DISTANT_THUNDER;
        if (!available(client.getSoundManager(), track)) return;
        if (level != world) changeWorld(client.getSoundManager(), level);
        PENDING.add(new PendingThunder(flash, track, System.nanoTime() + plan.travelNanos()));
    }

    @SubscribeEvent
    public static void clientTick(TickEvent.ClientTickEvent event) {
        long start = AtmosClient.start();
        try {
            clientTickMeasured(event);
        } finally {
            AtmosClient.finish(AtmosClient.Lane.WEATHER, start);
        }
    }

    private static void clientTickMeasured(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var client = Minecraft.getInstance();
        var level = client.level;
        var sounds = client.getSoundManager();
        if (level != world) changeWorld(sounds, level);
        if (level == null || client.isPaused() || muted) return;
        var camera = client.gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;
        var ear = ear(level, camera);
        currentShelter = ear.shelter();
        mixRain(sounds, camera.getEntity(), ear.shelter());
        if (tick % MIX_INTERVAL == 0) mixBeds(sounds, level, ear);
        long now = System.nanoTime();
        while (!PENDING.isEmpty() && PENDING.peek().arrives() <= now) {
            playThunder(sounds, ear, PENDING.remove());
        }
        if (tick % MIX_INTERVAL == 0) updateThunder(sounds, ear);
        tick++;
    }

    private static Ear ear(ClientLevel level, Camera camera) {
        var position = camera.getPosition();
        var listener = camera.getEntity();
        var feet = listener == null ? position : listener.position();
        double eye = listener == null ? position.y : listener.getEyeY();
        var shelter = WeatherShelter.sample(feet.x, feet.z, feet.y, eye,
                (columnX, columnZ) -> surfaceHeight(level, columnX, columnZ));
        return new Ear(position, BlockPos.containing(position), shelter);
    }

    private static OptionalInt surfaceHeight(ClientLevel level, int blockX, int blockZ) {
        var chunk = level.getChunkSource().getChunkNow(blockX >> 4, blockZ >> 4);
        return chunk == null ? OptionalInt.empty() : OptionalInt.of(
                chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, blockX & 15, blockZ & 15) + 1);
    }

    private static void playThunder(SoundManager sounds, Ear ear, PendingThunder pending) {
        var flash = pending.flash();
        var voice = thunderVoice(flash, ear, pending.track());
        if (voice.gain() <= 0f) return;
        THUNDER.removeIf(playing -> !sounds.isActive(playing.sound()));
        if (THUNDER.size() >= MAX_ACTIVE_THUNDER) {
            var quietest = THUNDER.stream().min(Comparator.comparingDouble(playing -> playing.sound().gain())).orElseThrow();
            if (quietest.sound().gain() >= voice.gain()) return;
            stop(sounds, quietest.sound());
            THUNDER.remove(quietest);
        }
        var sound = new AtmosphereSound(pending.track(), SoundSource.WEATHER, false, true, position(flash, ear), voice);
        sounds.play(sound);
        if (sounds.isActive(sound)) THUNDER.add(new PlayingThunder(flash, sound));
    }

    private static void updateThunder(SoundManager sounds, Ear ear) {
        for (Iterator<PlayingThunder> entries = THUNDER.iterator(); entries.hasNext();) {
            var playing = entries.next();
            if (!sounds.isActive(playing.sound())) {
                entries.remove();
                continue;
            }
            playing.sound().mix(position(playing.flash(), ear), thunderVoice(playing.flash(), ear, playing.sound().track));
        }
    }

    private static Vec3 position(StormFlash flash, Ear ear) {
        return thunderPanPosition(flash.blockX(), flash.blockZ(), ear.position());
    }

    private static Voice thunderVoice(StormFlash flash, Ear ear, Track track) {
        double range = distance(flash.blockX(), flash.blockZ(), ear.position().x, ear.position().z);
        return thunder(range, ear.shelter().cover(), ear.shelter().depth(), flash.strength(),
                track == Track.DISTANT_THUNDER);
    }

    private static void mixRain(SoundManager sounds, Entity listener, WeatherShelter shelter) {
        var rainMix = RainMix.SILENT;
        if (listener != null && replacesRain(sounds)) {
            var block = listener.blockPosition();
            var weather = WeatherClient.localWeather(block.getX(), block.getZ());
            rainMix = rain(weather.rain(), shelter, RainAudio.aboveRain(listener.getEyeY()));
        }
        SUBTLE_RAIN.mix(sounds, Track.RAIN_SUBTLE, Vec3.ZERO, rainMix.subtle());
        HEAVY_RAIN.mix(sounds, Track.RAIN_HEAVY, Vec3.ZERO, rainMix.heavy());
        INSIDE_RAIN.mix(sounds, Track.RAIN_INSIDE, Vec3.ZERO, rainMix.inside());
        AIRBORNE_RAIN.mix(sounds, Track.VANILLA_RAIN, Vec3.ZERO, rainMix.airborne());
    }

    private static void mixBeds(SoundManager sounds, ClientLevel level, Ear ear) {
        var block = ear.block();
        var weather = WeatherClient.localWeather(block.getX(), block.getZ());
        mixWind(sounds, level, ear, weather);
        mixBiome(sounds, level, ear);
        if (tick % STORM_SCAN_INTERVAL == 0) stormSources = findStormSources(ear);
        mixStormBed(sounds, ear, STORM_FIRST, stormSources == null ? null : stormSources.first());
        mixStormBed(sounds, ear, STORM_SECOND, stormSources == null ? null : stormSources.second());
    }

    private static void mixWind(SoundManager sounds, ClientLevel level, Ear ear, WeatherClient.LocalWeather weather) {
        float dust = weather.dust();
        boolean atum = level.dimension().equals(WeatherNetwork.ATUM);
        if (atum) {
            for (int step = -32; step <= 32; step += 32) {
                dust = Math.max(dust, WeatherClient.localWeather(ear.block().getX() + step, ear.block().getZ()).dust());
                dust = Math.max(dust, WeatherClient.localWeather(ear.block().getX(), ear.block().getZ() + step).dust());
            }
        }

        var windMix = wind(atum, weather.wind(), dust, weather.snow(), ear.position().y,
                ear.shelter().cover(), ear.shelter().depth());
        Track track = switch (windMix.track()) {
            case MEDIUM -> Track.WIND_MEDIUM;
            case HIGH -> Track.WIND_HIGH;
            case SNOW -> Track.SNOW_WIND;
        };
        WIND.mix(sounds, track, Vec3.ZERO, windMix.voice());
    }

    private static void mixBiome(SoundManager sounds, ClientLevel level, Ear ear) {
        Track track = biomeTrack(level, ear);
        float gain = track == null ? 0f : switch (track) {
            case EVIL, DARK_FOREST -> 0.45f;
            case SHORE -> 0.1008f;
            case FOREST, FOREST_NIGHT -> 0.52f;
            default -> 0f;
        };
        var acoustics = Acoustics.CLEAR;
        if (track != Track.DARK_FOREST && track != Track.EVIL) {
            float cover = ear.shelter().cover();
            float shelteredGain = 0.48f * (1f - unit(ear.shelter().depth() / SURFACE_MUFFLE_DEPTH));
            gain *= 1f - cover * (1f - shelteredGain);
            acoustics = new Acoustics(1f - 0.55f * cover, 0.2f * cover);
        }
        BIOME.mix(sounds, track, Vec3.ZERO, new Voice(gain, acoustics));
    }

    private static Track biomeTrack(ClientLevel level, Ear ear) {
        if (level.dimension().equals(Level.NETHER)) return Track.EVIL;
        if (level.dimension().location().equals(MIDNIGHT)) return Track.DARK_FOREST;
        var position = ear.block();
        if (!loaded(level, position)) return null;
        var biome = level.getBiome(position);
        String path = biome.unwrapKey().map(key -> key.location().getPath()).orElse("");
        if (level.dimension().equals(WeatherNetwork.TWILIGHT)
                && (path.contains("dark_forest") || path.contains("spooky_forest")
                || path.contains("dense_forest") || path.contains("dense_mushroom_forest"))) return Track.DARK_FOREST;
        if (biome.is(BiomeTags.IS_BEACH)) return Track.SHORE;
        int sea = level.getSeaLevel();
        if (Math.abs(position.getY() - sea) <= 12) {
            boolean ocean = biome.is(BiomeTags.IS_OCEAN);
            for (int offset : new int[]{-40, 40}) {
                if (coast(level, position.offset(offset, 0, 0), ocean)
                        || coast(level, position.offset(0, 0, offset), ocean)) return Track.SHORE;
            }
        }
        if (biome.is(BiomeTags.IS_FOREST) || path.contains("forest")) {
            return level.isDay() ? Track.FOREST : Track.FOREST_NIGHT;
        }
        return null;
    }

    private static boolean loaded(ClientLevel level, BlockPos position) {
        return level.getChunkSource().getChunkNow(position.getX() >> 4, position.getZ() >> 4) != null;
    }

    private static boolean coast(ClientLevel level, BlockPos position, boolean ocean) {
        if (!loaded(level, position)) return false;
        var biome = level.getBiome(position);
        return biome.is(BiomeTags.IS_BEACH) || biome.is(BiomeTags.IS_OCEAN) != ocean;
    }

    private static StormPair findStormSources(Ear ear) {
        if (!WeatherClient.hasWeather()) return null;
        var candidates = new ArrayList<StormSource>();
        int originX = Math.floorDiv(ear.block().getX(), STORM_STEP) * STORM_STEP + STORM_STEP / 2;
        int originZ = Math.floorDiv(ear.block().getZ(), STORM_STEP) * STORM_STEP + STORM_STEP / 2;
        for (int deltaZ = -960; deltaZ <= 960; deltaZ += STORM_STEP) {
            for (int deltaX = -960; deltaX <= 960; deltaX += STORM_STEP) {
                int blockX = originX + deltaX;
                int blockZ = originZ + deltaZ;
                double range = distance(blockX, blockZ, ear.position().x, ear.position().z);
                if (range > THUNDER_RANGE) continue;
                float precip = WeatherClient.precipitation(blockX, blockZ);
                if (precip < 0.68f) continue;
                float strength = unit(0.48f + (precip - 0.68f) * 1.7f);
                float score = strength * (1f - 0.65f * unit(range / THUNDER_RANGE));
                candidates.add(new StormSource(blockX, blockZ, strength, score));
            }
        }
        var first = candidates.stream().max(Comparator.comparingDouble(StormSource::score)).orElse(null);
        if (first == null) return null;
        var second = candidates.stream().filter(source -> source != first)
                .max(Comparator.comparingDouble(source -> secondScore(first, source, ear))).orElse(null);
        if (second == null) {
            Vec3 vector = first.position(ear).subtract(ear.position()).normalize();
            if (vector.lengthSqr() == 0d) vector = new Vec3(1d, 0d, 0d);
            second = new StormSource(first.blockX() - (int) (vector.z * 28),
                    first.blockZ() + (int) (vector.x * 28), first.strength(), first.score());
        }
        return new StormPair(first, second);
    }

    private static double secondScore(StormSource first, StormSource source, Ear ear) {
        var firstBearing = first.position(ear).subtract(ear.position()).normalize();
        var secondBearing = source.position(ear).subtract(ear.position()).normalize();
        return source.score() * (1d + (1d - firstBearing.dot(secondBearing)) * 0.5d);
    }

    private static void mixStormBed(SoundManager sounds, Ear ear, Layer layer, StormSource storm) {
        layer.mix(sounds, Track.STORM_BED, storm == null ? ear.position()
                        : thunderPanPosition(storm.blockX(), storm.blockZ(), ear.position()),
                storm == null ? Voice.SILENT : stormBed(ear.shelter().cover(), ear.shelter().depth(), storm.strength()));
    }

    static boolean replacesRain() {
        return replacesRain(Minecraft.getInstance().getSoundManager());
    }

    private static boolean replacesRain(SoundManager sounds) {
        return !muted && WeatherClient.hasWeather() && available(sounds, Track.RAIN_SUBTLE)
                && available(sounds, Track.RAIN_HEAVY) && available(sounds, Track.RAIN_INSIDE)
                && available(sounds, Track.VANILLA_RAIN);
    }

    @SubscribeEvent
    public static void registerDiagnostics(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("auramaudio")
                .executes(context -> {
                    context.getSource().sendSuccess(() -> Component.literal(status()), false);
                    return 1;
                })
                .then(Commands.literal("mute").executes(context -> {
                    setMuted(true);
                    context.getSource().sendSuccess(() -> Component.literal("Auram atmosphere muted. Other audio is unchanged."), false);
                    return 1;
                }))
                .then(Commands.literal("unmute").executes(context -> {
                    setMuted(false);
                    context.getSource().sendSuccess(() -> Component.literal("Auram atmosphere enabled."), false);
                    return 1;
                })));
    }

    private static void setMuted(boolean next) {
        if (muted == next) return;
        var client = Minecraft.getInstance();
        muted = next;
        changeWorld(client.getSoundManager(), client.level);
    }

    private static String status() {
        var sounds = Minecraft.getInstance().getSoundManager();
        var tracks = new ArrayList<String>();
        for (var layer : LAYERS) report(sounds, layer.active, tracks);
        for (var playing : THUNDER) report(sounds, playing.sound(), tracks);
        if (muted) return "Auram atmosphere is muted.";
        String active = tracks.isEmpty() ? "No Auram atmosphere sounds are active."
                : "Active Auram audio: " + String.join(", ", tracks) + ".";
        return currentShelter == WeatherShelter.UNAVAILABLE ? active
                : active + " Roof cover: " + Math.round(currentShelter.cover() * 100f) + "%.";
    }

    private static void report(SoundManager sounds, AtmosphereSound active, ArrayList<String> tracks) {
        if (active == null || !sounds.isActive(active) || active.getSound() == null) return;
        tracks.add(active.getSound().getLocation().getPath());
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void avoidDuplicateSurroundings(PlaySoundEvent event) {
        var id = event.getOriginalSound().getLocation();
        if (!id.getNamespace().equals("dsurround")) return;
        var biome = BIOME.track();
        String sound = id.getPath();
        if ((biome == Track.EVIL && sound.equals("dimension.nether"))
                || (biome == Track.SHORE && SHORE_BEDS.contains(sound))
                || ((biome == Track.FOREST || biome == Track.FOREST_NIGHT || biome == Track.DARK_FOREST) && FOREST_BEDS.contains(sound))
                || (WIND.track() != null && WIND_BEDS.contains(sound))) {
            event.setSound(null);
        }
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() == world) changeWorld(Minecraft.getInstance().getSoundManager(), null);
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        changeWorld(Minecraft.getInstance().getSoundManager(), null);
    }

    private static void changeWorld(SoundManager sounds, ClientLevel next) {
        world = next;
        tick = 0;
        stormSources = null;
        currentShelter = WeatherShelter.UNAVAILABLE;
        PENDING.clear();
        for (var playing : THUNDER) stop(sounds, playing.sound());
        THUNDER.clear();
        for (var layer : LAYERS) layer.reset(sounds);
    }

    private static boolean available(SoundManager sounds, Track track) {
        return sounds.getSoundEvent(track.id) != null;
    }

    private static void stop(SoundManager sounds, AtmosphereSound sound) {
        sounds.stop(sound);
        sound.halt();
    }

    private static final class Layer {
        private final SoundSource category;
        private final boolean directional;
        private AtmosphereSound active;

        private Layer(SoundSource category, boolean directional) {
            this.category = category;
            this.directional = directional;
        }

        Track track() {
            return active == null || active.gain() <= 0f ? null : active.track;
        }

        void mix(SoundManager sounds, Track track, Vec3 position, Voice voice) {
            if (active != null && !sounds.isActive(active)) {
                active.halt();
                active = null;
            }
            if (active != null) {
                if (active.track == track && voice.gain() > 0f) active.mix(position, voice);
                else active.fadeOut();
                return;
            }
            if (track == null || voice.gain() <= 0f || !available(sounds, track)) return;
            var options = Minecraft.getInstance().options;
            if (options.getSoundSourceVolume(category) <= 0f || options.getSoundSourceVolume(SoundSource.MASTER) <= 0f) return;
            active = new AtmosphereSound(track, category, true, directional, position, voice);
            sounds.play(active);
        }

        void reset(SoundManager sounds) {
            if (active != null) stop(sounds, active);
            active = null;
        }
    }
}
