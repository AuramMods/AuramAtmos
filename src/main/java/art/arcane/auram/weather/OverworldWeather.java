package art.arcane.auram.weather;

import art.arcane.auram.atmos.compat.nomadictents.TentDimensions;
import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.atmos.compat.nuclear.NuclearcraftWeather;
import art.arcane.auram.atmos.compat.thaumcraft.ThaumcraftFlux;
import art.arcane.auram.field.FieldCoordinates;
import art.arcane.auram.field.PortalFieldNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID)
public final class OverworldWeather {
    private static final ResourceLocation TWILIGHT_TYPE =
            ResourceLocation.fromNamespaceAndPath("twilightforest", "twilight_forest_type");
    private static volatile Session active;
    private static volatile Session activeAtum;
    private static final Map<ServerLevel, Session> DIMENSION_SESSIONS = new ConcurrentHashMap<>();
    private static final Map<ServerPlayer, Map<ResourceLocation, Set<ChunkPos>>> PORTAL_VIEWS = new IdentityHashMap<>();

    private record Session(ServerLevel level, WeatherSimulation simulation, WeatherStreaming streaming,
                           List<OwnedAnomaly> anomalies, WeatherSpeed speed) {}
    private record OwnedAnomaly(UUID player, WeatherAnomaly anomaly) {}

    private OverworldWeather() {}

    @SubscribeEvent
    public static void onServerStarting(ServerAboutToStartEvent event) {
        WeatherSettings.start(event.getServer());
    }

    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level) || TentDimensions.isTent(level)) return;
        var root = level.getServer().getWorldPath(LevelResource.ROOT);
        var dimension = level.dimension();
        var profile = precipitationProfile(level);
        boolean precipitation = WeatherNetwork.isPrecipitationDimension(profile);
        var sandstormPlanet = WeatherNetwork.sandstormPlanet(dimension);
        if (dimension.equals(WeatherNetwork.ATUM)) {
            var path = root.resolve("auram-weather").resolve("atum");
            activeAtum = new Session(level, new WeatherSimulation(path, level.getSeed() ^ 0x3b21a943ec270f72L,
                    null, WeatherSimulation.Mode.ATUM),
                    new WeatherStreaming(), new ArrayList<>(), WeatherSpeed.NORMAL);
        } else if (dimension.equals(Level.OVERWORLD)) {
            var path = root.resolve("auram-weather").resolve("overworld");
            active = new Session(level, new WeatherSimulation(path, level.getSeed() ^ 0x1d5aedbbcf12af1dL,
                    voxyClimate(level, root)), new WeatherStreaming(), new ArrayList<>(), WeatherSpeed.NORMAL);
        } else if (precipitation || sandstormPlanet != null || ModList.get().isLoaded("thaumaturge") || hasRadiationHooks()) {
            DIMENSION_SESSIONS.computeIfAbsent(level, ignored -> {
                // Reuse the existing per-dimension flux store so saved aura readings survive the upgrade.
                var path = DimensionType.getStorageFolder(dimension, root.resolve("auram-weather").resolve("flux"));
                long seed = level.getSeed() ^ (long) dimension.location().hashCode();
                var mode = profile.equals(WeatherNetwork.GLACIO) ? WeatherSimulation.Mode.GLACIO
                        : profile.equals(WeatherNetwork.TWILIGHT) ? WeatherSimulation.Mode.TWILIGHT
                        : sandstormPlanet != null ? sandstormPlanet.mode
                        : precipitation ? WeatherSimulation.Mode.OVERWORLD : WeatherSimulation.Mode.FLUX_ONLY;
                var simulation = new WeatherSimulation(path, seed, precipitation ? voxyClimate(level, root) : null, mode);
                return new Session(level, simulation, new WeatherStreaming(), new ArrayList<>(), WeatherSpeed.NORMAL);
            });
        }
    }

    // A planet keeps its own weather store and seed. Only the climate rules follow its dimension type.
    private static ResourceKey<Level> precipitationProfile(ServerLevel level) {
        var dimension = level.dimension();
        if (WeatherNetwork.isPrecipitationDimension(dimension) || WeatherNetwork.isDustDimension(dimension)
                || FieldCoordinates.frame(level) == null) return dimension;
        var type = level.dimensionTypeId();
        if (type.equals(BuiltinDimensionTypes.OVERWORLD) || type.equals(BuiltinDimensionTypes.OVERWORLD_CAVES)) {
            return Level.OVERWORLD;
        }
        return type.location().equals(TWILIGHT_TYPE) ? WeatherNetwork.TWILIGHT : dimension;
    }

    private static boolean hasRadiationHooks() {
        return ModList.get().isLoaded("nuclearcraft") && ModList.get().isLoaded("adapt");
    }

    private static VoxyWeatherBaseline voxyClimate(ServerLevel level, Path root) {
        if (!ModList.get().isLoaded("voxy")) return null;
        Map<ResourceLocation, WeatherClimate.BiomeSurface> climate = new HashMap<>();
        for (var biome : level.registryAccess().registryOrThrow(Registries.BIOME).holders().toList()) {
            climate.put(biome.key().location(), WeatherClimate.BiomeSurface.from(biome));
        }
        if (climate.isEmpty()) return null;
        var storage = DimensionType.getStorageFolder(level.dimension(), root).resolve("voxy-server").resolve("lod.sqlite");
        return VoxyWeatherBaseline.discover(storage, level.getMinBuildHeight(), level.getMaxBuildHeight(), Map.copyOf(climate));
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var config = WeatherSettings.forServer(event.getServer());
        if (config == null) return;
        tick(active, event.getServer(), config);
        tick(activeAtum, event.getServer(), config);
        for (var session : DIMENSION_SESSIONS.values()) tick(session, event.getServer(), config);
    }

    private static void tick(Session session, MinecraftServer server, WeatherSettings config) {
        if (session == null || session.level.getServer() != server) return;
        var level = session.level;
        var players = level.players();
        var portals = !PORTAL_VIEWS.isEmpty() && simulatedSession(level) == session
                ? portalCenters(level) : List.<WeatherSweep.Center>of();
        if (players.isEmpty() && portals.isEmpty()) {
            if (session.simulation.pause()) session.streaming.reset(players, level.dimension());
            return;
        }

        var centers = players.stream().map(player -> player.chunkPosition())
                .map(pos -> new WeatherSweep.Center(pos.x, pos.z)).toList();
        session.anomalies.removeIf(entry -> entry.anomaly.expiresAt() <= level.getGameTime());
        var anomalies = session.anomalies.stream().map(OwnedAnomaly::anomaly).toList();
        boolean enabled = config.enabled();
        int radius = config.radius();
        int interval = config.intervalMillis();
        double harmfulRate = enabled && hasRadiationHooks()
                ? NuclearcraftWeather.minimumHarmfulRate() : 0;
        session.simulation.input(new WeatherSimulation.Input(centers, level.getDayTime(), level.getGameTime(),
                radius, interval, config.chase(), enabled, anomalies, session.speed, harmfulRate,
                enabled ? portals : List.of()));
        if (!portals.isEmpty() && level.getGameTime() % 5 == 0) {
            boolean dust = WeatherNetwork.isDustDimension(level.dimension());
            var snapshot = session.simulation.snapshot();
            PortalFieldNetwork.publishWeather(level, dust,
                    (x, z) -> enabled ? WeatherCellEncoding.encode(snapshot.get(WeatherSweep.key(x, z))) : 0);
        }
        if (enabled) {
            int streamInterval = session.speed.intervalMillis(interval, System.nanoTime());
            session.streaming.tick(players, session.simulation, radius, streamInterval, level);
        } else {
            session.streaming.reset(players, level.dimension());
        }
    }

    /** Replace the weather demand for an observer's authorized portal destinations on the server thread. */
    public static void setPortalViews(ServerPlayer player, Map<ResourceLocation, Set<ChunkPos>> destinations) {
        if (destinations.isEmpty()) {
            PORTAL_VIEWS.remove(player);
            return;
        }
        Map<ResourceLocation, Set<ChunkPos>> copy = new HashMap<>();
        destinations.forEach((dimension, centers) -> copy.put(dimension, Set.copyOf(centers)));
        PORTAL_VIEWS.put(player, copy);
    }

    private static List<WeatherSweep.Center> portalCenters(ServerLevel level) {
        var dimension = level.dimension().location();
        var centers = new LinkedHashSet<WeatherSweep.Center>();
        PORTAL_VIEWS.forEach((observer, destinations) -> {
            if (observer.serverLevel().getServer() != level.getServer()) return;
            for (ChunkPos chunk : destinations.getOrDefault(dimension, Set.of())) {
                centers.add(new WeatherSweep.Center(chunk.x, chunk.z));
            }
        });
        return List.copyOf(centers);
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level && event.getChunk() instanceof LevelChunk chunk) {
            capture(level, chunk);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onAtmosphericChunkLoad(ChunkEvent.Load event) {
        captureAtmosphere(event, true);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onAtmosphericChunkUnload(ChunkEvent.Unload event) {
        captureAtmosphere(event, false);
    }

    private static void captureAtmosphere(ChunkEvent event, boolean loaded) {
        if (!(event.getLevel() instanceof ServerLevel level)
                || !(event.getChunk() instanceof LevelChunk chunk)) return;
        Session session = sessionFor(level);
        if (session == null || session.level != level) return;
        if (ModList.get().isLoaded("thaumaturge")) captureFlux(session, chunk);
        if (hasRadiationHooks()) NuclearcraftWeather.capture(level, chunk.getPos(), loaded);
    }

    public static void captureRadiation(ServerLevel level, ChunkPos pos, double rate, boolean loaded) {
        Session session = sessionFor(level);
        if (session != null && session.level == level) session.simulation.captureRadiation(pos.x, pos.z, rate, loaded);
    }

    public static double transportedRadiation(ServerLevel level, BlockPos pos) {
        Session session = sessionFor(level);
        if (!sessionEnabled(session, level)) return 0;
        return session.simulation.exposure(WeatherSweep.key(pos.getX() >> 4, pos.getZ() >> 4));
    }

    public static void airFilters(ServerLevel level, Map<ChunkPos, Double> removal) {
        Session session = sessionFor(level);
        if (session == null || session.level != level) return;
        var filters = new HashMap<Long, Double>();
        removal.forEach((pos, value) -> {
            if (value > 0 && Double.isFinite(value)) filters.put(WeatherSweep.key(pos.x, pos.z), Math.min(1, value));
        });
        session.simulation.airFilters(filters);
    }

    public static net.minecraft.world.phys.Vec3 falloutWind(ServerLevel level, BlockPos pos) {
        Session session = sessionFor(level);
        if (!sessionEnabled(session, level)) return net.minecraft.world.phys.Vec3.ZERO;
        var wind = session.simulation.windAt(pos.getX() >> 4, pos.getZ() >> 4, level.getGameTime(), session.speed);
        return new net.minecraft.world.phys.Vec3(wind.x(), 0, wind.z());
    }

    /** Called during Thaumaturge's loaded-chunk aura tick, on the server thread. */
    public static void settleFlux(ServerLevel level, LevelChunk chunk) {
        Session session = sessionFor(level);
        if (session == null || session.level != level || level.players().isEmpty()) return;
        var pos = chunk.getPos();
        boolean enabled = sessionEnabled(session, level);
        float airborne = enabled ? session.simulation.fluxSnapshot().airborne().get(WeatherSweep.key(pos.x, pos.z)) : 0f;
        float intensity = ThaumcraftFlux.settle(level, chunk, airborne);
        if (enabled && Float.isFinite(intensity)) session.simulation.captureFlux(pos.x, pos.z, intensity);
    }

    private static void captureFlux(Session session, LevelChunk chunk) {
        float intensity = ThaumcraftFlux.capture(session.level, chunk);
        if (Float.isFinite(intensity)) {
            var pos = chunk.getPos();
            session.simulation.captureFlux(pos.x, pos.z, intensity);
        }
    }

    public static void capture(ServerLevel level, ChunkAccess chunk) {
        Session session = precipitationSession(level);
        if (session != null && session.level == level) {
            var pos = chunk.getPos();
            session.simulation.capture(pos.x, pos.z, WeatherClimate.capture(chunk));
        }
    }

    public static boolean enabled(Level level) {
        return level instanceof ServerLevel server && sessionEnabled(precipitationSession(server), server);
    }

    /** Local multiplier relative to peak stock production, or UNAVAILABLE outside the weather field. */
    public static float windPower(Level level, BlockPos position) {
        if (!(level instanceof ServerLevel server)) return WindPower.UNAVAILABLE;
        Session session = simulatedSession(server);
        if (!sessionEnabled(session, server)) return WindPower.UNAVAILABLE;
        return session.simulation.windPower(position.getX() >> 4, position.getZ() >> 4,
                level.getGameTime(), session.speed);
    }

    static WeatherSimulation.Cell cell(ServerLevel level, int x, int z) {
        Session session = precipitationSession(level);
        return session != null && session.level == level ? session.simulation.cell(x, z) : null;
    }

    public static float[] blowingSand(ServerLevel level, BlockPos position) {
        if (!WeatherNetwork.isDustDimension(level.dimension())) return null;
        Session session = sessionFor(level);
        if (!sessionEnabled(session, level)) return null;
        return HaboobFront.sample(session.simulation.snapshot(), position.getX() >> 4, position.getZ() >> 4);
    }

    public static boolean precipitating(ServerLevel level, ChunkPos position) {
        WeatherSimulation.Cell cell = cell(level, position.x, position.z);
        return cell != null && countsAsVanillaPrecipitation(cell.precipitation());
    }

    public static boolean precipitating(ServerLevel level, BlockPos position) {
        WeatherSimulation.Cell cell = cell(level, position.getX() >> 4, position.getZ() >> 4);
        return cell != null && countsAsVanillaPrecipitation(cell.precipitation());
    }

    /** Published precipitation at a remote aperture. NaN identifies an unavailable weather field. */
    public static float portalPrecipitation(ServerLevel level, BlockPos position) {
        Session session = precipitationSession(level);
        if (!sessionEnabled(session, level)) return Float.NaN;
        var cell = session.simulation.cell(position.getX() >> 4, position.getZ() >> 4);
        return cell == null ? Float.NaN : cell.precipitation();
    }

    public static boolean countsAsVanillaPrecipitation(float precipitation) {
        return precipitation > 0.25f;
    }

    public static boolean storm(ServerLevel level, ChunkPos position) {
        WeatherSimulation.Cell cell = cell(level, position.x, position.z);
        if (cell == null || cell.precipitation() < 0.33f) {
            return false;
        }
        var sample = cell.sample();
        return sample.humidity() > 0.72f && sample.pressure() < 0.30f
                && sample.windX() * sample.windX() + sample.windZ() * sample.windZ() >= 0.16f;
    }

    private static Session sessionFor(ServerLevel level) {
        var dimension = level.dimension();
        if (dimension.equals(WeatherNetwork.ATUM)) return activeAtum;
        if (dimension.equals(Level.OVERWORLD)) return active;
        return DIMENSION_SESSIONS.get(level);
    }

    private static Session precipitationSession(ServerLevel level) {
        var session = sessionFor(level);
        return session != null && session.simulation.mode.precipitation() ? session : null;
    }

    private static Session simulatedSession(ServerLevel level) {
        var session = sessionFor(level);
        return session != null && session.simulation.mode != WeatherSimulation.Mode.FLUX_ONLY ? session : null;
    }

    private static boolean sessionEnabled(Session session, ServerLevel level) {
        if (session == null || session.level != level) return false;
        var settings = WeatherSettings.forServer(level.getServer());
        return settings != null && settings.enabled();
    }

    static boolean setSpeed(ServerLevel level, float multiplier, int seconds) {
        Session session = simulatedSession(level);
        if (!sessionEnabled(session, level)) return false;
        var speed = session.speed.change(multiplier, seconds, System.nanoTime());
        var updated = new Session(session.level, session.simulation, session.streaming, session.anomalies, speed);
        if (session == activeAtum) activeAtum = updated;
        else if (session == active) active = updated;
        else DIMENSION_SESSIONS.replace(level, session, updated);
        return true;
    }

    static boolean addAnomaly(ServerPlayer player, WeatherAnomaly anomaly) {
        Session session = simulatedSession(player.serverLevel());
        if (!sessionEnabled(session, player.serverLevel()) || session.anomalies.size() >= 128) {
            return false;
        }
        return session.anomalies.add(new OwnedAnomaly(player.getUUID(), anomaly));
    }

    static int clearAnomalies(ServerPlayer player) {
        Session session = simulatedSession(player.serverLevel());
        if (session == null || session.level != player.serverLevel()) {
            return 0;
        }
        int previous = session.anomalies.size();
        session.anomalies.removeIf(entry -> entry.player.equals(player.getUUID()));
        return previous - session.anomalies.size();
    }

    /** Read an independent field by chunk coordinate. Complete callbacks run on the weather worker. */
    public static CompletableFuture<Float> readField(ServerLevel level, ResourceLocation field,
                                                      int chunkX, int chunkZ, float resting) {
        Session session = active;
        if (session == null || session.level != level) {
            return CompletableFuture.failedFuture(new IllegalStateException("Overworld weather storage is unavailable"));
        }
        return session.simulation.readField("field/" + field, chunkX, chunkZ, resting);
    }

    /** Writing the resting value removes the entry. No terrain or chunk access is performed. */
    public static CompletableFuture<Void> writeField(ServerLevel level, ResourceLocation field,
                                                      int chunkX, int chunkZ, float value, float resting) {
        if (!Float.isFinite(value) || !Float.isFinite(resting)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Weather field values must be finite"));
        }
        Session session = active;
        if (session == null || session.level != level) {
            return CompletableFuture.failedFuture(new IllegalStateException("Overworld weather storage is unavailable"));
        }
        return session.simulation.writeField("field/" + field, chunkX, chunkZ, value, resting);
    }

    public record DebugLine(String label, String value) {}

    public static DebugLine debugLine(MinecraftServer server, ResourceKey<Level> dimension) {
        var level = server == null ? null : server.getLevel(dimension);
        Session session = level == null ? null : simulatedSession(level);
        if (session == null || session.level != level) return null;
        var stats = session.simulation.stats();
        var sandstormPlanet = WeatherNetwork.sandstormPlanet(dimension);
        String prefix = dimension.equals(WeatherNetwork.ATUM) ? "Atum "
                : sandstormPlanet != null ? sandstormPlanet.label + " "
                : dimension.equals(WeatherNetwork.ASTRAL) ? "Astral "
                : dimension.equals(WeatherNetwork.TWILIGHT) ? "Twilight " : "";
        return stats == null ? null : new DebugLine(prefix + "Weather", stats.debugValue());
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            Session session = DIMENSION_SESSIONS.remove(level);
            if (session != null) session.simulation.close();
        }
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        PORTAL_VIEWS.keySet().removeIf(player -> player.serverLevel().getServer() == event.getServer());
        WeatherSettings.stop(event.getServer());
        Session session = active;
        if (session != null && session.level.getServer() == event.getServer()) {
            active = null;
            session.simulation.close();
        }
        session = activeAtum;
        if (session != null && session.level.getServer() == event.getServer()) {
            activeAtum = null;
            session.simulation.close();
        }
        DIMENSION_SESSIONS.forEach((level, dimension) -> {
            if (level.getServer() == event.getServer() && DIMENSION_SESSIONS.remove(level, dimension)) {
                dimension.simulation.close();
            }
        });
    }
}
