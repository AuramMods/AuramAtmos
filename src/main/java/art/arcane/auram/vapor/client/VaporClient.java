package art.arcane.auram.vapor.client;

import art.arcane.auram.atmos.client.AtmosClient;
import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.field.ClientFieldSources;
import art.arcane.auram.field.ClientFieldSources.Key;
import art.arcane.auram.field.FieldFrames;
import art.arcane.auram.field.FieldNetwork;
import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.field.VoxelOccupancy;
import art.arcane.auram.field.VoxelOccupancy.SectionOccupancy;
import art.arcane.auram.field.WindField;
import art.arcane.auram.field.client.FieldInterestClient;
import art.arcane.auram.light.LightClient;
import art.arcane.auram.ship.client.ShipFields;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import java.util.function.Function;
import art.arcane.auram.vapor.VaporDemonstrators;
import art.arcane.auram.vapor.VaporNetwork;
import art.arcane.auram.vapor.VaporObstacles;
import art.arcane.auram.vapor.VaporState;
import art.arcane.auram.weather.client.WeatherClient;
import art.arcane.auram.wind.WindNetwork;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static art.arcane.auram.field.VoxelGrid.SECTION;
import static art.arcane.auram.field.VoxelGrid.SECTIONS;
import static art.arcane.auram.field.VoxelGrid.VAPOR;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT)
public final class VaporClient {
    private static final int SECTION_READS_PER_TICK = 4;
    private static final int LOD_READS_PER_BATCH = 4;
    private static final int MAX_WAITING_PULSES = 32;
    private static final int PULSE_WAIT_TICKS = 40;
    private static final SectionOccupancy EMPTY_SECTION = new SectionOccupancy(new BitSet());

    private static Session session;

    private VaporClient() {
    }

    @Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void clientSetup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> {
                VaporNetwork.setReceiver(VaporClient::scheduleFrame);
                FieldNetwork.setVaporReceiver(state -> Minecraft.getInstance().execute(() -> receiveState(state)));
                WindNetwork.setReceiver(frame -> Minecraft.getInstance().execute(() -> receiveWind(frame)));
            });
        }
    }

    private static void scheduleFrame(VaporNetwork.Frame frame) {
        Minecraft.getInstance().execute(() -> receive(frame));
    }

    private static void receive(VaporNetwork.Frame frame) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || !FieldInterestClient.enabled(FieldNetwork.VAPOR)
                || !level.dimension().location().equals(frame.dimension())) return;
        LightClient.setAlembicLights(level, frame.emitters());
        if (frame.emitters().isEmpty() && frame.pulses().isEmpty() && (session == null || session.level != level)) return;
        Session current = sessionFor(level);
        if (!current.emitters.equals(frame.emitters())) {
            current.emitters = frame.emitters();
            current.sourcesChanged = true;
        }
        for (var pulse : frame.pulses()) current.queuePulse(vaporSource(pulse));
    }

    private static void receiveState(VaporState state) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || !FieldInterestClient.enabled(FieldNetwork.VAPOR)
                || !level.dimension().location().equals(state.dimension())) return;
        Session current = sessionFor(level);
        if (state.initial()) current.remoteVapor.clear();
        for (var key : state.removed()) current.remoteVapor.remove(key);
        for (var source : state.changed()) current.remoteVapor.put(source.key(), source.emitter());
        if (state.initial() || !state.changed().isEmpty() || !state.removed().isEmpty()) {
            current.sourcesChanged = true;
            LightClient.setAlembicLights(level, List.copyOf(current.remoteVapor.values()));
        }
        for (var pulse : state.pulses()) current.queuePulse(vaporSource(pulse));
    }

    private static void receiveWind(WindNetwork.Frame frame) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || !FieldInterestClient.enabled(FieldNetwork.VAPOR)
                || !level.dimension().location().equals(frame.dimension())) return;
        if (frame.emitters().isEmpty() && frame.gusts().isEmpty() && (session == null || session.level != level)) return;
        Session current = sessionFor(level);
        if (!current.windEmitters.equals(frame.emitters())) {
            current.windEmitters = frame.emitters();
            current.sourcesChanged = true;
        }
        for (var gust : frame.gusts()) {
            if (!current.queueGust(windSource(gust))) break;
        }
    }

    static VaporVolume.Source vaporSource(VaporNetwork.Emitter source) {
        return new VaporVolume.Source(position(source.position()), source.rate(), 0, VaporDemonstrators.isFluxVapor(source));
    }

    static VaporVolume.Source vaporSource(VaporNetwork.Pulse pulse) {
        return new VaporVolume.Source(position(pulse.position()), pulse.density(), pulse.radius());
    }

    private static WindField.Source windSource(WindNetwork.Flow flow) {
        return new WindField.Source(position(flow.position()), flow.x(), flow.y(), flow.z());
    }

    static Position position(BlockPos pos) {
        return new Position(pos.getX(), pos.getY(), pos.getZ());
    }

    public static boolean localPulse(Level level, VaporNetwork.Pulse pulse) {
        if (!(level instanceof ClientLevel client) || !FieldInterestClient.enabled(FieldNetwork.VAPOR)
                || Minecraft.getInstance().level != level
                || level.isOutsideBuildHeight(pulse.position()) || !level.hasChunkAt(pulse.position())) return false;
        return sessionFor(client).queuePulse(vaporSource(pulse));
    }

    /**
     * Adds density that left a moving field, such as a ship hull, to the world field. Cells merge by block,
     * so a large leak is not limited by the pulse queue.
     */
    static void deposit(ClientLevel level, BlockPos pos, float density, float flux) {
        if (density <= 0.0f || !FieldInterestClient.enabled(FieldNetwork.VAPOR) || Minecraft.getInstance().level != level
                || level.isOutsideBuildHeight(pos)) return;
        sessionFor(level).deposit(position(pos), density, flux);
    }

    public static boolean localGust(Level level, WindNetwork.Flow gust) {
        if (!(level instanceof ClientLevel client) || !FieldInterestClient.enabled(FieldNetwork.VAPOR)
                || Minecraft.getInstance().level != level
                || level.isOutsideBuildHeight(gust.position()) || !level.hasChunkAt(gust.position())) return false;
        return sessionFor(client).queueGust(windSource(gust));
    }

    static VaporPlanet planet() {
        return session != null && session.level == Minecraft.getInstance().level ? session.planet : null;
    }

    static VaporWorker worker() {
        Session current = session;
        return current == null || current.level != Minecraft.getInstance().level ? null : current.worker;
    }

    static FieldFrames<VaporVolume.Snapshot> frames() {
        Session current = session;
        return current == null || current.level != Minecraft.getInstance().level
                ? FieldFrames.empty() : current.worker.frames();
    }

    private static Session sessionFor(ClientLevel level) {
        if (session == null || session.level != level) {
            reset();
            session = new Session(level);
        }
        return session;
    }

    public static void reset() {
        if (session != null) {
            session.lodWorld = null;
            if (session.lodRead != null) session.lodRead.cancel(false);
            session.worker.close();
            session = null;
            VaporTexture.releaseWorld();
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ClientTickEvent event) {
        long start = AtmosClient.start();
        try {
            tickMeasured(event);
        } finally {
            AtmosClient.finish(AtmosClient.Lane.VAPOR, start);
        }
    }

    private static void tickMeasured(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft client = Minecraft.getInstance();
        ClientLevel level = client.level;
        if (session != null && level != session.level) reset();
        var camera = client.getCameraEntity();
        if (level == null || camera == null || !FieldInterestClient.enabled(FieldNetwork.VAPOR)) return;

        boolean paused = client.isPaused();
        BlockPos center = BlockPos.containing(camera.getEyePosition());
        var planet = VaporPlanet.forLevel(level, session == null ? null : session.planet);
        if (session != null && session.origin != null && session.planet != planet) reset();
        var physical = planet == null ? position(center) : planet.cameraCell(camera.getEyePosition());
        var origin = VoxelGrid.vaporOriginAround(physical.x(), physical.y(), physical.z());
        var localOrigin = VoxelGrid.vaporOriginAround(center.getX(), center.getY(), center.getZ());
        VaporAmbient.Sources local = paused || VaporAtmosphere.current() == null
                ? VaporAmbient.Sources.EMPTY : VaporAmbient.sample(level, camera.blockPosition(), origin, planet);
        Map<Key, VaporNetwork.Emitter> machines = Map.of();
        if (!paused && VaporAtmosphere.current() != null) {
            if (planet == null) machines = LocalMachineVapor.collect(level, localOrigin);
            else {
                machines = new LinkedHashMap<>();
                for (var storage : planet.storageOrigins(origin)) machines.putAll(LocalMachineVapor.collect(level, storage));
            }
        }
        Object lodWorld = paused ? null : VoxyVaporSections.world();
        if (session != null || !local.empty() || !machines.isEmpty() || lodWorld != null
                || ClientFieldSources.VAPOR.has(level) || ClientFieldSources.WIND.has(level)) {
            var current = sessionFor(level);
            current.planet = planet;
            current.tick(origin, center, paused, local, machines, lodWorld);
            VaporTexture.pumpCompute();
        }
    }

    @SubscribeEvent
    public static void levelUnloaded(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level) {
            LocalMachineVapor.unload(level);
            ShipFields.unload(level);
        }
        Session current = session;
        if (current != null && event.getLevel() == current.level) reset();
    }

    @SubscribeEvent
    public static void chunkLoaded(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ClientLevel level && event.getChunk() instanceof LevelChunk chunk) {
            for (var entity : chunk.getBlockEntities().values()) machineAdded(level, entity);
        }
        if (session != null && event.getLevel() == session.level && event.getChunk() instanceof LevelChunk chunk) {
            session.invalidateColumn(chunk, false);
        }
    }

    @SubscribeEvent
    public static void chunkUnloaded(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level) LocalMachineVapor.unload(level, event.getChunk().getPos());
        if (session != null && event.getLevel() == session.level && event.getChunk() instanceof LevelChunk chunk) {
            session.invalidateColumn(chunk, true);
        }
    }

    public static void machineAdded(ClientLevel level, BlockEntity entity) {
        if (!entity.isRemoved()) LocalMachineVapor.add(level, entity);
    }

    public static void machineRemoved(ClientLevel level, BlockPos pos) {
        LocalMachineVapor.remove(level, pos);
    }

    public static void blockChanged(ClientLevel level, BlockPos pos) {
        if (session == null || session.level != level) return;
        session.blockChanged(pos);
    }

    private record WaitingPulse(VaporVolume.Source source, int expiresAt) {
    }

    private record WaitingGust(WindField.Source source, int expiresAt) {}

    private static final class Deposit {
        private float density;
        private float flux;
        private int expiresAt;
    }

    private static final class Session {
        private final ClientLevel level;
        private final String dimension;
        private final VaporWorker worker = new VaporWorker();
        private final Map<Position, SectionOccupancy> sections = new HashMap<>();
        private final Map<Position, LevelChunk> knownChunks = new LinkedHashMap<>();
        private final List<Position> window = new ArrayList<>();
        private final Set<Position> pendingVanilla = new LinkedHashSet<>();
        private final List<Position> lodWindow = new ArrayList<>();
        private volatile Set<Position> lodParents = Set.of();
        private final Map<Position, Map<Key, VaporNetwork.Emitter>> lodEmitters = new HashMap<>();
        private volatile Object lodWorld;
        private VoxyVaporSections lodReader;
        private int lodCursor;
        private int nextLodSweep;
        private final Set<Position> dirtyLodParents = new LinkedHashSet<>();
        private Map<Position, Integer> lodRequest = Map.of();
        private CompletableFuture<Map<Position, VoxyVaporSections.Tile>> lodRead;
        private final ArrayDeque<WaitingPulse> pulses = new ArrayDeque<>();
        private final ArrayDeque<WaitingGust> gusts = new ArrayDeque<>();
        private final Map<Position, Deposit> deposits = new LinkedHashMap<>();
        private List<WindNetwork.Emitter> windEmitters = List.of();
        private List<VaporNetwork.Emitter> emitters = List.of();
        private final Map<Key, VaporNetwork.Emitter> remoteVapor = new LinkedHashMap<>();
        private final List<WindNetwork.Emitter> ownedWind = new ArrayList<>();
        private final List<VaporNetwork.Emitter> ownedVapor = new ArrayList<>();
        private List<WindNetwork.Emitter> previousWind = List.of();
        private List<VaporNetwork.Emitter> previousVapor = List.of();
        private Map<Key, VaporNetwork.Emitter> previousMachines = Map.of();
        private List<WindField.Source> wind = List.of();
        private List<VaporVolume.Source> vapor = List.of();
        private boolean sourcesChanged;
        private VaporPlanet planet;
        private final Set<Position> storageWindow = new HashSet<>();
        private List<Position> storageOrigins = List.of();
        private Position origin;
        private Position firstSection;
        private Position lastSection;
        private VoxelOccupancy input;
        private VaporErosionSnapshot erosion;
        private BiomeManager sampledManager;
        private Function<BlockPos, Holder<Biome>> rainSampler;
        private VaporAtmosphere atmosphere;
        private VaporWeatherWind.Roof weatherRoof;
        private int nextRoofSample;
        private VaporAtmosphere.Sample weather;
        private boolean refreshWeather = true;
        private boolean changed;
        private int ticks;

        private Session(ClientLevel level) {
            this.level = level;
            this.dimension = level.dimension().location().toString();
        }

        private boolean queuePulse(VaporVolume.Source pulse) {
            if (pulses.size() == MAX_WAITING_PULSES) return false;
            pulses.addLast(new WaitingPulse(pulse, ticks + PULSE_WAIT_TICKS));
            return true;
        }

        private void deposit(Position pos, float density, float flux) {
            var deposit = deposits.computeIfAbsent(pos, ignored -> new Deposit());
            deposit.density += density;
            deposit.flux += flux;
            deposit.expiresAt = ticks + PULSE_WAIT_TICKS;
        }

        private boolean queueGust(WindField.Source gust) {
            if (gusts.size() == MAX_WAITING_PULSES) return false;
            gusts.addLast(new WaitingGust(gust, ticks + PULSE_WAIT_TICKS));
            return true;
        }

        private void tick(Position next, BlockPos camera, boolean paused, VaporAmbient.Sources local,
                          Map<Key, VaporNetwork.Emitter> machines, Object lodWorld) {
            if (paused) {
                worker.submit(input, erosion, VaporWeatherWind.CALM, List.of(), true, List.of(), List.of(), List.of());
                return;
            }
            ticks++;
            if (!next.equals(origin)) moveWindow(next, camera);
            mergeSources(machines);
            if (hasSimulationWork() || !local.empty()) readSections();
            readLodSections(lodWorld);
            if (changed) {
                input = new VoxelOccupancy(origin, planet == null ? sections : planet.assemble(sections), planet != null);
                changed = false;
            }
            for (var pulse : local.puffs()) queuePulse(pulse);
            List<VaporVolume.Source> ready = new ArrayList<>();
            var pending = pulses.iterator();
            while (pending.hasNext()) {
                WaitingPulse pulse = pending.next();
                if (ticks - pulse.expiresAt >= 0 || !inWindow(pulse.source.position().section())) {
                    pending.remove();
                } else if (pulseReady(pulse.source)) {
                    ready.add(planet == null ? pulse.source : planet.project(pulse.source));
                    pending.remove();
                }
            }
            var deposited = deposits.entrySet().iterator();
            while (deposited.hasNext()) {
                var entry = deposited.next();
                Position pos = entry.getKey();
                Deposit deposit = entry.getValue();
                var cell = planet == null ? pos : planet.cell(pos);
                var section = depositSection(cell);
                if (ticks - deposit.expiresAt >= 0 || !inWindow(section)) {
                    deposited.remove();
                } else if (sections.containsKey(section)) {
                    float density = Math.min(1.0f, deposit.density);
                    float flux = density * Math.min(1.0f, deposit.flux / deposit.density);
                    if (flux > 0) ready.add(new VaporVolume.Source(cell, flux, 0, true));
                    if (density > flux) ready.add(new VaporVolume.Source(cell, density - flux, 0));
                    deposit.density -= density;
                    deposit.flux = Math.max(0, deposit.flux - flux);
                    if (deposit.density <= 0) deposited.remove();
                }
            }
            List<VaporVolume.Source> continuous = vapor;
            if (!local.burning().isEmpty()) {
                continuous = new ArrayList<>(continuous);
                if (planet == null) continuous.addAll(local.burning());
                else for (var source : local.burning()) continuous.add(planet.project(source));
            }
            boolean movingVapor = !continuous.isEmpty() || !ready.isEmpty()
                    || worker.frames().current() != null || VaporTexture.computeActive();
            VaporWeatherWind weatherWind = VaporWeatherWind.CALM;
            if (movingVapor) {
                updateErosion();
                if (WeatherClient.hasWeather() || WeatherClient.hasDustWeather()) {
                    if (weatherRoof == null || !weatherRoof.covers(origin) || ticks - nextRoofSample >= 0) {
                        weatherRoof = VaporWeatherWind.Roof.capture(level, origin, weatherRoof);
                        nextRoofSample = ticks + 5;
                    }
                    weatherWind = VaporWeatherWind.sample(weatherRoof);
                }
            }
            List<WindField.Source> readyGusts = List.of();
            if (!gusts.isEmpty()) {
                readyGusts = new ArrayList<>();
                var iterator = gusts.iterator();
                while (iterator.hasNext()) {
                    WaitingGust gust = iterator.next();
                    Position section = gust.source.position().section();
                    if (ticks - gust.expiresAt >= 0 || !inWindow(section)) {
                        iterator.remove();
                    } else if (sections.containsKey(section)) {
                        readyGusts.add(planet == null ? gust.source : planet.project(gust.source));
                        iterator.remove();
                    }
                }
            }
            worker.submit(input, erosion, weatherWind, continuous, false, ready, wind, readyGusts);
        }

        private void mergeSources(Map<Key, VaporNetwork.Emitter> machines) {
            ownedVapor.clear();
            ownedWind.clear();
            for (var storage : storageOrigins) {
                ClientFieldSources.VAPOR.collect(level, storage, ownedVapor);
                ClientFieldSources.WIND.collect(level, storage, ownedWind);
            }
            ownedVapor.addAll(machines.values());
            for (var entry : lodEmitters.values()) {
                entry.forEach((key, source) -> {
                    if (!remoteVapor.containsKey(key) && !ClientFieldSources.VAPOR.contains(level, key)) ownedVapor.add(source);
                });
            }
            if (sourcesChanged || !previousVapor.equals(ownedVapor) || !previousMachines.equals(machines)) {
                if (remoteVapor.isEmpty()) {
                    vapor = ClientFieldSources.mergeLegacy(emitters, ownedVapor,
                            source -> new Key(source.id(), source.position()), VaporClient::vaporSource);
                } else {
                    vapor = new ArrayList<>(ownedVapor.size() + remoteVapor.size());
                    for (var source : ownedVapor) vapor.add(vaporSource(source));
                    remoteVapor.forEach((key, source) -> {
                        if (!ClientFieldSources.VAPOR.contains(level, key) && !machines.containsKey(key)) vapor.add(vaporSource(source));
                    });
                }
                if (planet != null) vapor = vapor.stream().map(planet::project).toList();
                previousVapor = List.copyOf(ownedVapor);
                previousMachines = machines;
            }
            if (sourcesChanged || !previousWind.equals(ownedWind)) {
                wind = ClientFieldSources.mergeLegacy(windEmitters, ownedWind,
                        source -> new Key(source.id(), source.flow().position()), source -> windSource(source.flow()));
                if (planet != null) wind = wind.stream().map(planet::project).toList();
                previousWind = List.copyOf(ownedWind);
            }
            sourcesChanged = false;
        }

        private void updateErosion() {
            VaporAtmosphere configured = VaporAtmosphere.current();
            if (!refreshWeather && atmosphere == configured && ticks % 5 != 0) return;
            VaporAtmosphere.Sample local = configured == null ? null
                    : configured.sample(dimension, level.getDayTime(), level.getRainLevel(1.0f));
            if (!refreshWeather && atmosphere == configured && Objects.equals(weather, local)) return;

            BlockPos.MutableBlockPos sample = new BlockPos.MutableBlockPos();
            var manager = level.getBiomeManager();
            if (local != null && local.rain() > 0 && sampledManager != manager) {
                sampledManager = manager;
                if (manager.getClass() == BiomeManager.class) {
                    rainSampler = AtmosClient.rainSampler(manager);
                } else {
                    rainSampler = null;
                }
            }
            erosion = VaporErosionSnapshot.capture(configured, local, origin, planet, sections::containsKey,
                    (x, z) -> level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z),
                    (x, y, z) -> {
                        sample.set(x, y, z);
                        return (rainSampler == null ? level.getBiome(sample) : rainSampler.apply(sample))
                                .value().hasPrecipitation();
                    });
            atmosphere = configured;
            weather = local;
            refreshWeather = false;
        }

        private void moveWindow(Position next, BlockPos camera) {
            origin = next;
            refreshWeather = true;
            changed = true;
            var previousOrigins = storageOrigins;
            storageOrigins = planet == null ? List.of(next) : planet.storageOrigins(next);
            var first = next.section();
            var last = VAPOR.lastSection(next);
            if (planet == null && first.equals(firstSection) && last.equals(lastSection)) return;
            if (planet != null && sameSections(previousOrigins, storageOrigins)) return;
            firstSection = first;
            lastSection = last;
            window.clear();
            storageWindow.clear();
            var cubeCenter = planet == null ? position(camera).section() : planet.cell(position(camera)).section();
            for (var storage : storageOrigins) {
                var low = storage.section();
                var high = VAPOR.lastSection(storage);
                for (int x = low.x(); x <= high.x(); x++) {
                    for (int y = low.y(); y <= high.y(); y++) {
                        for (int z = low.z(); z <= high.z(); z++) {
                            var pos = new Position(x, y, z);
                            if (planet != null && (!planet.intersectsSurface(pos) || !storageWindow.add(pos))) continue;
                            window.add(pos);
                        }
                    }
                }
            }
            Map<Position, Integer> distances = new HashMap<>();
            for (var pos : window) {
                var physical = planet == null ? pos : planet.cell(new Position(pos.x()*16+8, pos.y()*16+8, pos.z()*16+8)).section();
                distances.put(pos, distance(physical, cubeCenter));
            }
            window.sort(Comparator.comparingInt(distances::get));
            sections.keySet().removeIf(section -> !inWindow(section));
            knownChunks.keySet().removeIf(section -> !inWindow(section));
            lodEmitters.keySet().removeIf(section -> !inWindow(section));
            lodWindow.clear();
            var parents = new HashSet<Position>();
            for (Position section : window) {
                Position parent = new Position(section.x() >> 1, section.y() >> 1, section.z() >> 1);
                if (parents.add(parent)) lodWindow.add(parent);
            }
            lodParents = Set.copyOf(parents);
            lodCursor = 0;
            nextLodSweep = ticks;
            pendingVanilla.clear();
            for (Position section : window) {
                if (!knownChunks.containsKey(section)) pendingVanilla.add(section);
            }
        }

        private static boolean sameSections(List<Position> before, List<Position> after) {
            if (before.isEmpty() || before.size() != after.size()) return false;
            for (int i = 0; i < before.size(); i++) {
                var a = before.get(i);
                var b = after.get(i);
                if (!a.section().equals(b.section()) || !VAPOR.lastSection(a).equals(VAPOR.lastSection(b))) return false;
            }
            return true;
        }

        private boolean hasSimulationWork() {
            return !vapor.isEmpty() || !wind.isEmpty() || !pulses.isEmpty() || !gusts.isEmpty() || !deposits.isEmpty()
                    || worker.frames().current() != null || VaporTexture.computeActive();
        }

        private Position depositSection(Position cell) {
            return (planet == null ? cell : planet.storage(cell.x(), cell.y(), cell.z())).section();
        }

        private void readSections() {
            int reads = 0;
            for (Position deposit : deposits.keySet()) {
                var cell = planet == null ? deposit : planet.cell(deposit);
                if (readVanillaSection(depositSection(cell)) && ++reads == SECTION_READS_PER_TICK) return;
            }
            // A distant source should start as soon as its chunk arrives.
            if (planet != null) {
                for (var pulse : pulses) {
                    if (readVanillaSection(pulse.source.position().section()) && ++reads == SECTION_READS_PER_TICK) return;
                }
                for (var source : remoteVapor.values()) {
                    if (readVanillaSection(position(source.position()).section()) && ++reads == SECTION_READS_PER_TICK) return;
                }
            }
            if (planet == null) for (VaporVolume.Source source : vapor) {
                if (readVanillaSection(source.position().section()) && ++reads == SECTION_READS_PER_TICK) return;
            }
            var pending = pendingVanilla.iterator();
            while (pending.hasNext()) {
                Position section = pending.next();
                pending.remove();
                if (readVanillaSection(section) && ++reads == SECTION_READS_PER_TICK) return;
            }
        }

        private boolean readVanillaSection(Position section) {
            if (knownChunks.containsKey(section) || !inWindow(section)) return false;
            int index = level.getSectionIndexFromSectionY(section.y());
            if (index < 0 || index >= level.getSectionsCount()) return false;
            LevelChunk chunk = level.getChunkSource().getChunk(section.x(), section.z(), ChunkStatus.FULL, false);
            if (chunk == null) return false;
            LevelChunkSection blocks = chunk.getSection(index);
            sections.put(section, blocks.hasOnlyAir() ? EMPTY_SECTION : readSection(section, blocks));
            knownChunks.put(section, chunk);
            lodEmitters.remove(section);
            changed = true;
            refreshWeather = true;
            return true;
        }

        private void readLodSections(Object world) {
            if (lodWorld != world) {
                lodWorld = world;
                lodReader = world == null ? null : new VoxyVaporSections();
                if (lodRead != null) lodRead.cancel(false);
                lodRead = null;
                sections.keySet().removeIf(section -> !knownChunks.containsKey(section));
                lodEmitters.clear();
                changed = true;
                lodCursor = 0;
                nextLodSweep = ticks;
            }
            if (world == null) return;
            if (lodRead != null) {
                if (!lodRead.isDone()) return;
                try {
                    var tiles = lodRead.join();
                    lodRequest.forEach((parent, mask) -> acceptLodTiles(parent, mask, tiles));
                } catch (CompletionException error) {
                    LogUtils.getLogger().debug("Could not read Voxy vapor terrain {}", lodRequest, error);
                }
                lodRead = null;
            }
            if (ticks % 2 != 0) return;
            var batch = new LinkedHashMap<Position, Integer>();
            var dirty = dirtyLodParents.iterator();
            while (dirty.hasNext() && batch.size() < LOD_READS_PER_BATCH) {
                Position parent = dirty.next();
                dirty.remove();
                if (lodParents.contains(parent)) addMissingTiles(batch, parent);
            }
            if (ticks >= nextLodSweep) {
                while (lodCursor < lodWindow.size() && batch.size() < LOD_READS_PER_BATCH) {
                    Position parent = lodWindow.get(lodCursor++);
                    if (!batch.containsKey(parent)) addMissingTiles(batch, parent);
                }
                if (lodCursor == lodWindow.size()) {
                    lodCursor = 0;
                    nextLodSweep = ticks + 80;
                }
            }
            if (!batch.isEmpty()) {
                lodRequest = Map.copyOf(batch);
                lodRead = lodReader.read(world, lodRequest, parent -> lodWorld == world && lodParents.contains(parent));
            }
        }

        private void addMissingTiles(Map<Position, Integer> batch, Position parent) {
            int mask = 0;
            for (int y = parent.y() * 2; y < parent.y() * 2 + 2; y++) {
                if (level.getSectionIndexFromSectionY(y) < 0 || level.getSectionIndexFromSectionY(y) >= level.getSectionsCount()) continue;
                for (int z = parent.z() * 2; z < parent.z() * 2 + 2; z++) {
                    for (int x = parent.x() * 2; x < parent.x() * 2 + 2; x++) {
                        Position section = new Position(x, y, z);
                        if (inWindow(section) && level.getChunkSource().getChunkNow(x, z) == null) mask |= childBit(x, y, z);
                    }
                }
            }
            if (mask != 0) batch.put(parent, mask);
        }

        private int childBit(int x, int y, int z) {
            return 1 << (((y & 1) << 2) | ((z & 1) << 1) | (x & 1));
        }

        private void acceptLodTiles(Position parent, int mask, Map<Position, VoxyVaporSections.Tile> tiles) {
            if (!lodParents.contains(parent)) return;
            for (int y = parent.y() * 2; y < parent.y() * 2 + 2; y++) {
                for (int z = parent.z() * 2; z < parent.z() * 2 + 2; z++) {
                    for (int x = parent.x() * 2; x < parent.x() * 2 + 2; x++) {
                        if ((mask & childBit(x, y, z)) == 0) continue;
                        Position section = new Position(x, y, z);
                        if (!inWindow(section) || level.getChunkSource().getChunkNow(x, z) != null) continue;
                        VoxyVaporSections.Tile tile = tiles.get(section);
                        if (tile == null) {
                            changed |= sections.remove(section) != null;
                            lodEmitters.remove(section);
                            continue;
                        }
                        if (!tile.occupancy().equals(sections.put(section, tile.occupancy()))) changed = true;
                        if (tile.emitters().isEmpty()) lodEmitters.remove(section);
                        else lodEmitters.put(section, tile.emitters());
                    }
                }
            }
        }

        private SectionOccupancy readSection(Position section, LevelChunkSection blocks) {
            BitSet occupied = new BitSet(SECTION * SECTION * SECTION);
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int z = 0; z < SECTION; z++) {
                for (int y = 0; y < SECTION; y++) {
                    for (int x = 0; x < SECTION; x++) {
                        var state = blocks.getBlockState(x, y, z);
                        if (state.isAir()) continue;
                        pos.set(section.x() * SECTION + x, section.y() * SECTION + y, section.z() * SECTION + z);
                        if (VaporObstacles.blocksVapor(level, pos, state)) {
                            occupied.set(SECTIONS.index(x, y, z));
                        }
                    }
                }
            }
            return new SectionOccupancy(occupied);
        }

        private void invalidateColumn(LevelChunk chunk, boolean unloading) {
            var pos = chunk.getPos();
            if (unloading && lodWorld != null) {
                // Keep the last observed collision while Voxy catches up to the vanilla unload.
                for (Position section : window) {
                    if (section.x() == pos.x && section.z() == pos.z && knownChunks.remove(section, chunk)) {
                        dirtyLodParents.add(new Position(section.x() >> 1, section.y() >> 1, section.z() >> 1));
                    }
                }
                return;
            }
            for (Position section : window) {
                if (section.x() != pos.x || section.z() != pos.z || (unloading && knownChunks.get(section) != chunk)) continue;
                sections.remove(section);
                knownChunks.remove(section);
                lodEmitters.remove(section);
                if (!unloading) pendingVanilla.add(section);
                changed = true;
                refreshWeather = true;
            }
        }

        private void blockChanged(BlockPos pos) {
            Position section = position(pos).section();
            SectionOccupancy previous = sections.get(section);
            if (previous == null) return;
            var state = level.getBlockState(pos);
            boolean blocked = VaporObstacles.blocksVapor(level, pos, state);
            var updated = previous.with(pos.getX() & (SECTION - 1), pos.getY() & (SECTION - 1),
                    pos.getZ() & (SECTION - 1), blocked);
            if (previous != updated) {
                sections.put(section, updated);
                changed = true;
            }
        }

        private boolean pulseReady(VaporVolume.Source pulse) {
            var pos = pulse.position();
            int radius = pulse.radius();
            var low = new Position(pos.x() - radius, pos.y() - radius, pos.z() - radius).section();
            var high = new Position(pos.x() + radius, pos.y() + radius, pos.z() + radius).section();
            for (var section : window) {
                if (section.x() >= low.x() && section.x() <= high.x()
                        && section.y() >= low.y() && section.y() <= high.y()
                        && section.z() >= low.z() && section.z() <= high.z()
                        && !sections.containsKey(section)
                        && level.getChunkSource().getChunk(section.x(), section.z(), ChunkStatus.FULL, false) != null
                        && level.getSectionIndexFromSectionY(section.y()) >= 0
                        && level.getSectionIndexFromSectionY(section.y()) < level.getSectionsCount()) return false;
            }
            return sections.containsKey(pos.section());
        }

        private boolean inWindow(Position section) {
            if (planet != null) return storageWindow.contains(section);
            // The sorted window contains every section in these inclusive bounds.
            return firstSection != null
                    && section.x() >= firstSection.x() && section.x() <= lastSection.x()
                    && section.y() >= firstSection.y() && section.y() <= lastSection.y()
                    && section.z() >= firstSection.z() && section.z() <= lastSection.z();
        }
    }

    private static int distance(Position a, Position b) {
        return Math.abs(a.x() - b.x()) + Math.abs(a.y() - b.y()) + Math.abs(a.z() - b.z());
    }
}
