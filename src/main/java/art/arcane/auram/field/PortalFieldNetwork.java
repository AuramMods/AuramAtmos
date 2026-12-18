package art.arcane.auram.field;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.rf.RfFlow;
import art.arcane.auram.rf.RfNetwork;
import art.arcane.auram.rf.RfState;
import art.arcane.auram.vapor.VaporNetwork;
import art.arcane.auram.vapor.VaporState;
import art.arcane.auram.vapor.VaporDemonstrators;
import art.arcane.auram.weather.OverworldWeather;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;

/** Delivers independently addressable field snapshots for server-authorized Optics destinations. */
@Mod.EventBusSubscriber(modid = AuramAtmos.MODID)
public final class PortalFieldNetwork {
    private static final String VERSION = "1";
    private static final int MAX_REGIONS = 128;
    private static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder
            .named(ResourceLocation.fromNamespaceAndPath(AuramAtmos.NAMESPACE, "portal_fields"))
            .networkProtocolVersion(() -> VERSION)
            .clientAcceptedVersions(NetworkRegistry.acceptMissingOr(VERSION))
            .serverAcceptedVersions(NetworkRegistry.acceptMissingOr(VERSION))
            .simpleChannel();
    private static final Map<ServerPlayer, Map<Region, Watch>> WATCHERS = new IdentityHashMap<>();
    private static final Map<ServerPlayer, Map<WeatherRegion, WeatherFrame>> WEATHER_SENT = new IdentityHashMap<>();
    private static Consumer<RfFrame> rfReceiver = frame -> {};
    private static Consumer<VaporFrame> vaporReceiver = frame -> {};
    private static Consumer<WeatherFrame> weatherReceiver = frame -> {};
    private static Consumer<VaporRoof> vaporRoofReceiver = frame -> {};

    private PortalFieldNetwork() {}

    public static void register() {
        CHANNEL.messageBuilder(RfFrame.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(RfFrame::write)
                .decoder(RfFrame::read)
                .consumerMainThread((frame, context) -> rfReceiver.accept(frame))
                .add();
        CHANNEL.messageBuilder(VaporFrame.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(VaporFrame::write)
                .decoder(VaporFrame::read)
                .consumerMainThread((frame, context) -> vaporReceiver.accept(frame))
                .add();
        CHANNEL.messageBuilder(WeatherFrame.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(WeatherFrame::write)
                .decoder(WeatherFrame::read)
                .consumerMainThread((frame, context) -> weatherReceiver.accept(frame))
                .add();
        CHANNEL.messageBuilder(VaporRoof.class, 3, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(VaporRoof::write)
                .decoder(VaporRoof::read)
                .consumerMainThread((roof, context) -> vaporRoofReceiver.accept(roof))
                .add();
    }

    public static void setRfReceiver(Consumer<RfFrame> listener) {
        rfReceiver = listener;
    }

    public static void setVaporReceiver(Consumer<VaporFrame> listener) {
        vaporReceiver = listener;
    }

    public static void setWeatherReceiver(Consumer<WeatherFrame> listener) {
        weatherReceiver = listener;
    }

    public static void setVaporRoofReceiver(Consumer<VaporRoof> listener) {
        vaporRoofReceiver = listener;
    }

    public static void setPortalViews(ServerPlayer player, Map<ResourceLocation, Set<BlockPos>> destinations) {
        Map<Region, Watch> previous = WATCHERS.getOrDefault(player, Map.of());
        var current = new LinkedHashMap<Region, Watch>();
        if (!destinations.isEmpty() && CHANNEL.isRemotePresent(player.connection.connection)) {
            destinations.forEach((dimension, positions) -> {
                for (BlockPos position : positions) {
                    if (current.size() >= MAX_REGIONS) break;
                    var region = Region.at(dimension, position);
                    current.computeIfAbsent(region, key -> previous.getOrDefault(key, new Watch()));
                }
            });
        }
        for (var entry : previous.entrySet()) {
            var region = entry.getKey();
            if (current.containsKey(region)) continue;
            var watch = entry.getValue();
            if (!watch.rf.edges().isEmpty()) sendRf(player, region, true, List.of(), List.of());
            if (!watch.vapor.sources().isEmpty()) sendVapor(player, region, true, List.of(), List.of(), List.of());
            if (watch.roof != null) sendVaporRoof(player, new VaporRoof(region, new short[0]));
        }
        if (current.isEmpty()) WATCHERS.remove(player);
        else WATCHERS.put(player, current);
        var delivered = WEATHER_SENT.get(player);
        if (delivered != null) {
            var retained = new HashSet<WeatherRegion>();
            for (var region : current.keySet()) retained.add(WeatherRegion.at(region));
            delivered.keySet().removeIf(region -> {
                if (retained.contains(region)) return false;
                sendWeather(player, new WeatherFrame(region, false, new int[0]));
                return true;
            });
            if (delivered.isEmpty()) WEATHER_SENT.remove(player);
        }
    }

    public static boolean hasViews(ServerLevel level) {
        return WATCHERS.entrySet().stream().anyMatch(entry -> watchesLevel(level, entry));
    }

    public static boolean needsRfRoutes(ServerLevel level) {
        return WATCHERS.entrySet().stream().anyMatch(entry -> watchesLevel(level, entry)
                && FieldNetwork.interested(entry.getKey(), FieldNetwork.RF));
    }

    public static boolean needsVaporSources(ServerLevel level) {
        return WATCHERS.entrySet().stream().anyMatch(entry -> watchesLevel(level, entry)
                && FieldNetwork.interested(entry.getKey(), FieldNetwork.VAPOR));
    }

    private static boolean watchesLevel(ServerLevel level, Map.Entry<ServerPlayer, Map<Region, Watch>> watcher) {
        return watcher.getKey().serverLevel().getServer() == level.getServer()
                && watcher.getValue().keySet().stream().anyMatch(region -> region.dimension().equals(level.dimension().location()));
    }

    public static void prepareVaporSources(ServerLevel level) {
        var dimension = level.dimension().location();
        for (var observer : WATCHERS.entrySet()) {
            var player = observer.getKey();
            if (player.serverLevel().getServer() != level.getServer() || !FieldNetwork.interested(player, FieldNetwork.VAPOR)) continue;
            int revision = FieldNetwork.revision(player, FieldNetwork.VAPOR);
            observer.getValue().forEach((region, watch) -> {
                if (!region.dimension().equals(dimension)) return;
                if (watch.vaporChunks == null || watch.vaporScanRevision != revision) {
                    watch.vaporChunks = new LevelChunk[9];
                    watch.vaporScanRevision = revision;
                }
                var base = region.vaporOrigin().section();
                int index = 0;
                for (int z = 0; z < 3; z++) {
                    for (int x = 0; x < 3; x++, index++) {
                        var chunk = level.getChunkSource().getChunkNow(base.x() + x, base.z() + z);
                        if (watch.vaporChunks[index] == chunk) continue;
                        watch.vaporChunks[index] = chunk;
                        if (chunk != null) VaporDemonstrators.readPortalEmitters(level, chunk, base.y());
                    }
                }
            });
        }
    }

    public static void publishRf(ServerLevel level, List<RfFlow.Sample> samples) {
        if (WATCHERS.isEmpty()) return;
        var regions = new HashMap<Region, Map<RfFlow.Edge, RfFlow.Sample>>();
        var dimension = level.dimension().location();
        for (var observer : WATCHERS.entrySet()) {
            ServerPlayer player = observer.getKey();
            if (player.serverLevel().getServer() != level.getServer()) continue;
            var views = observer.getValue();
            boolean interested = FieldNetwork.interested(player, FieldNetwork.RF);
            int interestRevision = FieldNetwork.revision(player, FieldNetwork.RF);
            views.forEach((region, watch) -> {
                if (!region.dimension().equals(dimension)) return;
                var previous = watch.rf;
                var current = interested ? regions.computeIfAbsent(region, key -> select(key, samples))
                        : Map.<RfFlow.Edge, RfFlow.Sample>of();
                if (current.isEmpty() && previous.edges().isEmpty()) return;
                boolean initial = previous.revision() != interestRevision;
                var changed = current.values().stream()
                        .filter(sample -> initial || !sample.equals(previous.edges().get(sample.edge()))).toList();
                var removed = initial ? List.<RfFlow.Edge>of() : previous.edges().keySet().stream()
                        .filter(edge -> !current.containsKey(edge)).toList();
                if (initial || !changed.isEmpty() || !removed.isEmpty()) sendRf(player, region, initial, changed, removed);
                watch.rf = current.isEmpty() ? SentRf.EMPTY : new SentRf(interestRevision, current);
            });
        }
    }

    private static Map<RfFlow.Edge, RfFlow.Sample> select(Region region, List<RfFlow.Sample> samples) {
        var center = SectionPos.of(region.section()).center();
        var base = VoxelGrid.originAround(center.getX(), center.getY(), center.getZ());
        var selected = new LinkedHashMap<RfFlow.Edge, RfFlow.Sample>();
        samples.stream().filter(sample -> {
            var block = BlockPos.of(sample.edge().position());
            return VoxelGrid.BLOCKS.contains(block.getX() - base.x(), block.getY() - base.y(), block.getZ() - base.z());
        }).sorted(Comparator.<RfFlow.Sample>comparingDouble(sample -> BlockPos.of(sample.edge().position()).distSqr(center))
                .thenComparingLong(sample -> sample.edge().position())
                .thenComparingInt(sample -> sample.edge().axis()))
                .limit(RfNetwork.MAX_EDGES).forEach(sample -> selected.put(sample.edge(), sample));
        return selected;
    }

    private static void sendRf(ServerPlayer player, Region region, boolean initial, List<RfFlow.Sample> changed,
                             List<RfFlow.Edge> removed) {
        var state = new RfState(region.dimension(), initial, changed, removed);
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new RfFrame(region.section(), state));
    }

    public static void publishVapor(ServerLevel level, List<VaporState.Source> sources, List<VaporNetwork.Pulse> pulses) {
        if (WATCHERS.isEmpty()) return;
        var regions = new HashMap<Region, VaporSelection>();
        var roofs = new HashMap<WeatherRegion, short[]>();
        boolean simulateWeather = OverworldWeather.enabled(level);
        long tick = level.getGameTime();
        var dimension = level.dimension().location();
        for (var observer : WATCHERS.entrySet()) {
            var player = observer.getKey();
            if (player.serverLevel().getServer() != level.getServer()) continue;
            boolean interested = FieldNetwork.interested(player, FieldNetwork.VAPOR);
            int revision = FieldNetwork.revision(player, FieldNetwork.VAPOR);
            observer.getValue().forEach((region, watch) -> {
                if (!region.dimension().equals(dimension)) return;
                var previous = watch.vapor;
                var current = interested ? regions.computeIfAbsent(region, key -> selectVapor(key, sources, pulses))
                        : VaporSelection.EMPTY;
                if (current.sources().isEmpty() && current.pulses().isEmpty() && previous.sources().isEmpty()) return;
                boolean initial = previous.revision() != revision;
                var changed = current.sources().values().stream()
                        .filter(source -> initial || !source.equals(previous.sources().get(source.key()))).toList();
                var removed = initial ? List.<ClientFieldSources.Key>of() : previous.sources().keySet().stream()
                        .filter(key -> !current.sources().containsKey(key)).toList();
                if (initial || !changed.isEmpty() || !removed.isEmpty() || !current.pulses().isEmpty()) {
                    sendVapor(player, region, initial, changed, removed, current.pulses());
                }
                if (simulateWeather && interested && tick >= watch.nextRoof) {
                    var heights = roofs.computeIfAbsent(WeatherRegion.at(region), key -> VaporRoof.capture(level, key.x, key.z));
                    if (!Arrays.equals(watch.roof, heights)) {
                        watch.roof = heights;
                        sendVaporRoof(player, new VaporRoof(region, heights));
                    }
                    watch.nextRoof = tick + 20;
                }
                watch.vapor = current.sources().isEmpty() ? SentVapor.EMPTY : new SentVapor(revision, current.sources());
            });
        }
    }

    private static VaporSelection selectVapor(Region region, List<VaporState.Source> sources, List<VaporNetwork.Pulse> pulses) {
        var center = SectionPos.of(region.section()).center();
        var selected = new LinkedHashMap<ClientFieldSources.Key, VaporState.Source>();
        var base = region.vaporOrigin();
        sources.stream().filter(source -> insideVapor(base, source.emitter().position()))
                .sorted(Comparator.<VaporState.Source>comparingDouble(source -> source.emitter().position().distSqr(center))
                        .thenComparing(source -> source.key().provider()).thenComparing(source -> source.key().anchor()))
                .limit(VaporNetwork.MAX_EMITTERS_PER_CLIENT).forEach(source -> selected.put(source.key(), source));
        var selectedPulses = pulses.stream().filter(pulse -> insideVapor(base, pulse.position()))
                .limit(VaporNetwork.MAX_PULSES_PER_TICK).toList();
        return new VaporSelection(selected, selectedPulses);
    }

    private static boolean insideVapor(VoxelGrid.Position base, BlockPos position) {
        return VoxelGrid.PORTAL_VAPOR.contains(position.getX() - base.x(), position.getY() - base.y(),
                position.getZ() - base.z());
    }

    private static void sendVapor(ServerPlayer player, Region region, boolean initial, List<VaporState.Source> changed,
                                  List<ClientFieldSources.Key> removed, List<VaporNetwork.Pulse> pulses) {
        var state = new VaporState(region.dimension(), initial, changed, removed, pulses);
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new VaporFrame(region.section(), state));
    }

    public static void publishWeather(ServerLevel level, boolean dust, IntBinaryOperator cell) {
        if (WATCHERS.isEmpty()) return;
        var current = new HashMap<WeatherRegion, WeatherFrame>();
        var dimension = level.dimension().location();
        for (var observer : WATCHERS.entrySet()) {
            var player = observer.getKey();
            if (player.serverLevel().getServer() != level.getServer()) continue;
            var delivered = WEATHER_SENT.computeIfAbsent(player, ignored -> new HashMap<>());
            for (var region : observer.getValue().keySet()) {
                if (!region.dimension().equals(dimension)) continue;
                var key = WeatherRegion.at(region);
                var frame = current.computeIfAbsent(key, column -> WeatherFrame.sample(column, dust, cell));
                var previous = delivered.get(key);
                if (previous == null ? frame.cells.length == 0
                        : previous.dust == frame.dust && Arrays.equals(previous.cells, frame.cells)) continue;
                sendWeather(player, frame);
                if (frame.cells.length == 0) delivered.remove(key);
                else delivered.put(key, frame);
            }
            if (delivered.isEmpty()) WEATHER_SENT.remove(player);
        }
    }

    private static void sendWeather(ServerPlayer player, WeatherFrame frame) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), frame);
    }

    private static void sendVaporRoof(ServerPlayer player, VaporRoof roof) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), roof);
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            WATCHERS.remove(player);
            WEATHER_SENT.remove(player);
        }
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        WATCHERS.keySet().removeIf(player -> player.serverLevel().getServer() == event.getServer());
        WEATHER_SENT.keySet().removeIf(player -> player.serverLevel().getServer() == event.getServer());
    }

    public record Region(ResourceLocation dimension, long section) {
        public static Region at(ResourceLocation dimension, BlockPos position) {
            return new Region(dimension, SectionPos.asLong(position));
        }

        public VoxelGrid.Position vaporOrigin() {
            return VoxelGrid.portalVaporOrigin(SectionPos.x(section), SectionPos.y(section), SectionPos.z(section));
        }
    }

    public record RfFrame(long section, RfState state) {
        void write(FriendlyByteBuf out) {
            out.writeLong(section);
            RfState.encode(state, out);
        }

        static RfFrame read(FriendlyByteBuf in) {
            return new RfFrame(in.readLong(), RfState.decode(in));
        }

        public Region region() {
            return new Region(state.dimension(), section);
        }
    }

    public record VaporFrame(long section, VaporState state) {
        void write(FriendlyByteBuf out) {
            out.writeLong(section);
            VaporState.encode(state, out);
        }

        static VaporFrame read(FriendlyByteBuf in) {
            return new VaporFrame(in.readLong(), VaporState.decode(in));
        }

        public Region region() {
            return new Region(state.dimension(), section);
        }
    }

    public record WeatherRegion(ResourceLocation dimension, int x, int z) {
        private static WeatherRegion at(Region region) {
            return new WeatherRegion(region.dimension(), SectionPos.x(region.section()), SectionPos.z(region.section()));
        }

        public static WeatherRegion at(ResourceLocation dimension, BlockPos position) {
            return new WeatherRegion(dimension, position.getX() >> 4, position.getZ() >> 4);
        }
    }

    public record WeatherFrame(WeatherRegion region, boolean dust, int[] cells) {
        public static final int RADIUS = 4;
        public static final int SIDE = RADIUS * 2 + 1;

        public int cell(int chunkX, int chunkZ) {
            int x = chunkX - region.x + RADIUS;
            int z = chunkZ - region.z + RADIUS;
            if (cells.length == 0 || x < 0 || x >= SIDE || z < 0 || z >= SIDE) return 0;
            return cells[z * SIDE + x];
        }

        private static WeatherFrame sample(WeatherRegion region, boolean dust, IntBinaryOperator source) {
            int[] cells = new int[SIDE * SIDE];
            boolean present = false;
            for (int z = 0; z < SIDE; z++) {
                for (int x = 0; x < SIDE; x++) {
                    int cell = source.applyAsInt(region.x + x - RADIUS, region.z + z - RADIUS);
                    cells[z * SIDE + x] = cell;
                    present |= cell != 0;
                }
            }
            return new WeatherFrame(region, dust, present ? cells : new int[0]);
        }

        private void write(FriendlyByteBuf out) {
            out.writeResourceLocation(region.dimension);
            out.writeInt(region.x);
            out.writeInt(region.z);
            out.writeBoolean(dust);
            out.writeBoolean(cells.length != 0);
            for (int cell : cells) out.writeInt(cell);
        }

        private static WeatherFrame read(FriendlyByteBuf in) {
            var region = new WeatherRegion(in.readResourceLocation(), in.readInt(), in.readInt());
            boolean dust = in.readBoolean();
            int[] cells = in.readBoolean() ? new int[SIDE * SIDE] : new int[0];
            for (int i = 0; i < cells.length; i++) cells[i] = in.readInt();
            return new WeatherFrame(region, dust, cells);
        }
    }

    public record VaporRoof(Region region, short[] heights) {
        public static final short UNKNOWN = Short.MAX_VALUE;
        private static final int SIDE = VoxelGrid.PORTAL_VAPOR.side();

        private static short[] capture(ServerLevel level, int x, int z) {
            short[] heights = new short[SIDE * SIDE];
            Arrays.fill(heights, UNKNOWN);
            for (int dz = 0; dz < SIDE; dz += VoxelGrid.SECTION) {
                for (int dx = 0; dx < SIDE; dx += VoxelGrid.SECTION) {
                    var chunk = level.getChunkSource().getChunkNow(x - 1 + (dx >> 4), z - 1 + (dz >> 4));
                    if (chunk == null) continue;
                    for (int row = 0; row < VoxelGrid.SECTION; row++) {
                        for (int column = 0; column < VoxelGrid.SECTION; column++) {
                            int height = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, column, row) + 1;
                            heights[(dz + row) * SIDE + dx + column] = (short) height;
                        }
                    }
                }
            }
            return heights;
        }

        private void write(FriendlyByteBuf out) {
            out.writeResourceLocation(region.dimension);
            out.writeLong(region.section);
            out.writeBoolean(heights.length != 0);
            for (short height : heights) out.writeShort(height);
        }

        private static VaporRoof read(FriendlyByteBuf in) {
            var region = new Region(in.readResourceLocation(), in.readLong());
            short[] heights = in.readBoolean() ? new short[SIDE * SIDE] : new short[0];
            for (int i = 0; i < heights.length; i++) heights[i] = in.readShort();
            return new VaporRoof(region, heights);
        }
    }

    private static final class Watch {
        private SentRf rf = SentRf.EMPTY;
        private SentVapor vapor = SentVapor.EMPTY;
        private LevelChunk[] vaporChunks;
        private int vaporScanRevision;
        private short[] roof;
        private long nextRoof;
    }

    private record VaporSelection(Map<ClientFieldSources.Key, VaporState.Source> sources, List<VaporNetwork.Pulse> pulses) {
        private static final VaporSelection EMPTY = new VaporSelection(Map.of(), List.of());
    }

    private record SentVapor(int revision, Map<ClientFieldSources.Key, VaporState.Source> sources) {
        private static final SentVapor EMPTY = new SentVapor(-1, Map.of());
    }

    private record SentRf(int revision, Map<RfFlow.Edge, RfFlow.Sample> edges) {
        private static final SentRf EMPTY = new SentRf(-1, Map.of());
    }
}
