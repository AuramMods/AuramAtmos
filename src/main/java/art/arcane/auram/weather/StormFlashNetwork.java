package art.arcane.auram.weather;

import art.arcane.auram.atmos.AuramAtmos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.function.Consumer;

final class StormFlashNetwork {
    private static final String VERSION = "1";
    private static final ResourceLocation NAME = ResourceLocation.fromNamespaceAndPath(AuramAtmos.NAMESPACE, "storm_flash");
    private static final SimpleChannel CHANNEL = NetworkRegistry.ChannelBuilder.named(NAME)
            .networkProtocolVersion(() -> VERSION)
            .clientAcceptedVersions(NetworkRegistry.acceptMissingOr(VERSION))
            .serverAcceptedVersions(NetworkRegistry.acceptMissingOr(VERSION))
            .simpleChannel();
    private static volatile Consumer<StormFlash> receiver = flash -> {};

    private StormFlashNetwork() {}

    static void register() {
        CHANNEL.messageBuilder(StormFlash.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(StormFlash::encode)
                .decoder(StormFlash::decode)
                .consumerMainThread((flash, context) -> receiver.accept(flash))
                .add();
    }

    static void receiver(Consumer<StormFlash> consumer) {
        receiver = consumer;
    }

    static void send(ServerPlayer player, StormFlash flash) {
        var connection = player.connection.connection;
        var peer = NetworkHooks.getConnectionData(connection);
        if (connection.isMemoryConnection() || (peer != null && VERSION.equals(peer.getChannels().get(NAME)))) {
            CHANNEL.sendTo(flash, connection, NetworkDirection.PLAY_TO_CLIENT);
        }
    }
}
