package art.arcane.auram.weather;

import art.arcane.auram.atmos.AuramAtmos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

public final class WeatherNetwork {
    public static final ResourceKey<Level> ATUM =
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("atum", "atum"));
    public static final ResourceKey<Level> GLACIO =
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("ad_astra", "glacio"));
    public static final ResourceKey<Level> TWILIGHT =
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("twilightforest", "twilight_forest"));
    public static final ResourceKey<Level> ASTRAL =
            ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("astral_dimension", "astral_dimension"));
    public static final int TILE_SIZE = 16;
    public static final int TILE_CELLS = TILE_SIZE * TILE_SIZE;
    private static final String VERSION = "2";
    private static final ResourceLocation NAME = ResourceLocation.fromNamespaceAndPath(AuramAtmos.NAMESPACE, "weather");
    private static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder.named(NAME)
            .networkProtocolVersion(() -> VERSION)
            .clientAcceptedVersions(NetworkRegistry.acceptMissingOr(VERSION))
            .serverAcceptedVersions(NetworkRegistry.acceptMissingOr(VERSION))
            .simpleChannel();

    public static boolean isPrecipitationDimension(ResourceKey<Level> dimension) {
        return dimension.equals(Level.OVERWORLD) || dimension.equals(TWILIGHT) || dimension.equals(ASTRAL)
                || dimension.equals(GLACIO);
    }

    public static boolean isDustDimension(ResourceKey<Level> dimension) {
        return dimension.equals(ATUM) || sandstormPlanet(dimension) != null;
    }

    public enum SandstormPlanet {
        MARS("mars", "Mars", 0, WeatherSimulation.Mode.MARS),
        VENUS("venus", "Venus", 1, WeatherSimulation.Mode.VENUS),
        MERCURY("mercury", "Mercury", 2, WeatherSimulation.Mode.MERCURY);

        private final ResourceKey<Level> dimension;
        public final String label;
        public final int shaderProfile;
        final WeatherSimulation.Mode mode;

        SandstormPlanet(String name, String label, int shaderProfile, WeatherSimulation.Mode mode) {
            this.dimension = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("ad_astra", name));
            this.label = label;
            this.shaderProfile = shaderProfile;
            this.mode = mode;
        }
    }

    private static final SandstormPlanet[] SANDSTORM_PLANETS = SandstormPlanet.values();

    public static SandstormPlanet sandstormPlanet(ResourceKey<Level> dimension) {
        for (var planet : SANDSTORM_PLANETS) {
            if (planet.dimension.equals(dimension)) return planet;
        }
        return null;
    }

    public record Window(long id, int x, int z, int radius, int interval, ResourceKey<Level> dimension,
                         boolean localFlux, boolean localPrecipitation, int surveyRank) {
        public Window(long id, int x, int z, int radius, int interval, ResourceKey<Level> dimension,
                      boolean localFlux, boolean localPrecipitation) {
            this(id, x, z, radius, interval, dimension, localFlux, localPrecipitation, 0);
        }

        public Window(long id, int x, int z, int radius, int interval, ResourceKey<Level> dimension) {
            this(id, x, z, radius, interval, dimension, false,
                    !dimension.equals(Level.OVERWORLD) && isPrecipitationDimension(dimension));
        }

        public boolean atum() { return dimension.equals(ATUM); }
        public boolean dust() { return isDustDimension(dimension); }
        public boolean precipitation() {
            return dimension.equals(Level.OVERWORLD) || (localPrecipitation && !dust());
        }
        public boolean fluxOnly() { return !dust() && !precipitation(); }
    }
    public record Tile(long window, int x, int z, int[] cells, byte[] flux, byte[] radiation, byte[] survey) {
        public Tile(long window, int x, int z, int[] cells, byte[] flux, byte[] radiation) {
            this(window, x, z, cells, flux, radiation, null);
        }
    }
    private static final byte[] EMPTY_FIELD = new byte[TILE_CELLS];
    private record ShaderOverride(boolean clear) {}

    private static volatile Consumer<Window> windowConsumer = window -> {};
    private static volatile Consumer<Tile> tileConsumer = tile -> {};
    private static volatile Consumer<Boolean> overrideConsumer = clear -> {};
    private static volatile ToIntFunction<ServerPlayer> survey = player -> 0;

    private WeatherNetwork() {}

    public static void installFalloutSurvey(ToIntFunction<ServerPlayer> rank) {
        survey = rank;
    }

    static int surveyRank(ServerPlayer player) {
        return Math.max(0, Math.min(3, survey.applyAsInt(player)));
    }

    public static void register() {
        StormFlashNetwork.register();
        CHANNEL.messageBuilder(Window.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((window, buf) -> {
                    buf.writeLong(window.id);
                    buf.writeInt(window.x);
                    buf.writeInt(window.z);
                    buf.writeShort(window.radius);
                    buf.writeShort(window.interval);
                    boolean extraDimension = !window.dimension().equals(Level.OVERWORLD);
                    boolean surveying = window.surveyRank > 0;
                    if (extraDimension || window.localFlux() || surveying) buf.writeBoolean(window.atum());
                    // Keep the legacy dimension and flux prefix before the local precipitation capability.
                    if (!window.atum() && (extraDimension || window.localFlux() || surveying)) {
                        buf.writeResourceLocation(window.dimension().location());
                    }
                    if (window.localFlux() || window.localPrecipitation() || surveying) buf.writeBoolean(window.localFlux());
                    if (window.localPrecipitation() || surveying) buf.writeBoolean(window.localPrecipitation());
                    if (surveying) buf.writeByte(window.surveyRank);
                })
                .decoder(buf -> {
                    long id = buf.readLong();
                    int x = buf.readInt();
                    int z = buf.readInt();
                    int radius = buf.readUnsignedShort();
                    int interval = buf.readUnsignedShort();
                    boolean atum = buf.isReadable() && buf.readBoolean();
                    var dimension = atum ? ATUM : buf.isReadable()
                            ? ResourceKey.create(Registries.DIMENSION, buf.readResourceLocation()) : Level.OVERWORLD;
                    boolean localFlux = buf.isReadable() && buf.readBoolean();
                    boolean localPrecipitation = buf.isReadable() && buf.readBoolean();
                    int rank = buf.isReadable() ? Math.min(3, buf.readUnsignedByte()) : 0;
                    return new Window(id, x, z, radius, interval, dimension, localFlux, localPrecipitation, rank);
                })
                .consumerMainThread((window, context) -> windowConsumer.accept(window))
                .add();
        CHANNEL.messageBuilder(Tile.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((tile, buf) -> {
                    buf.writeLong(tile.window);
                    buf.writeInt(tile.x);
                    buf.writeInt(tile.z);
                    for (int cell : tile.cells) {
                        buf.writeInt(cell);
                    }
                    if (tile.flux != null || tile.radiation != null || tile.survey != null) {
                        buf.writeBytes(tile.flux == null ? EMPTY_FIELD : tile.flux);
                    }
                    if (tile.radiation != null || tile.survey != null) {
                        buf.writeBytes(tile.radiation == null ? EMPTY_FIELD : tile.radiation);
                    }
                    if (tile.survey != null) buf.writeBytes(tile.survey);
                })
                .decoder(buf -> {
                    long id = buf.readLong();
                    int x = buf.readInt();
                    int z = buf.readInt();
                    int[] cells = new int[TILE_CELLS];
                    for (int i = 0; i < cells.length; i++) {
                        cells[i] = buf.readInt();
                    }
                    byte[] flux = null;
                    byte[] radiation = null;
                    int tailLength = buf.readableBytes();
                    if (tailLength != 0 && tailLength != TILE_CELLS && tailLength != 2 * TILE_CELLS && tailLength != 3 * TILE_CELLS) {
                        throw new IllegalArgumentException("Invalid weather tile length: " + tailLength);
                    }
                    if (tailLength >= TILE_CELLS) {
                        flux = new byte[TILE_CELLS];
                        buf.readBytes(flux);
                    }
                    if (tailLength >= 2 * TILE_CELLS) {
                        radiation = new byte[TILE_CELLS];
                        buf.readBytes(radiation);
                        if (Arrays.equals(flux, EMPTY_FIELD)) flux = null;
                        if (Arrays.equals(radiation, EMPTY_FIELD)) radiation = null;
                    }
                    byte[] survey = null;
                    if (tailLength == 3 * TILE_CELLS) {
                        survey = new byte[TILE_CELLS];
                        buf.readBytes(survey);
                    }
                    return new Tile(id, x, z, cells, flux, radiation, survey);
                })
                .consumerMainThread((tile, context) -> tileConsumer.accept(tile))
                .add();
        CHANNEL.messageBuilder(ShaderOverride.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((override, buf) -> buf.writeBoolean(override.clear))
                .decoder(buf -> new ShaderOverride(buf.readBoolean()))
                .consumerMainThread((override, context) -> overrideConsumer.accept(override.clear))
                .add();
    }

    public static void receivers(Consumer<Window> windowReceiver, Consumer<Tile> tileReceiver,
                                 Consumer<Boolean> overrideReceiver, Consumer<StormFlash> flashReceiver) {
        windowConsumer = windowReceiver;
        tileConsumer = tileReceiver;
        overrideConsumer = overrideReceiver;
        StormFlashNetwork.receiver(flashReceiver);
    }

    static boolean supported(ServerPlayer player) {
        var connection = player.connection.connection;
        var peer = NetworkHooks.getConnectionData(connection);
        return connection.isMemoryConnection() || (peer != null && VERSION.equals(peer.getChannels().get(NAME)));
    }

    static void send(ServerPlayer player, Object message) {
        CHANNEL.sendTo(message, player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
    }

    static void override(ServerPlayer player, boolean clear) {
        send(player, new ShaderOverride(clear));
    }
}
