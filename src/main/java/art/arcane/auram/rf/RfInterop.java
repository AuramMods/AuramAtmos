package art.arcane.auram.rf;

import art.arcane.auram.atmos.AuramAtmos;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;

import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class RfInterop {
    private static volatile RouteObserver enderObserver = (level, route, visual) -> visual;

    private RfInterop() {}

    @FunctionalInterface
    public interface RouteObserver {
        IntConsumer observe(ServerLevel level, long[] route, IntConsumer visual);
    }

    public static void setEnderObserver(RouteObserver observer) {
        enderObserver = observer;
    }

    @SubscribeEvent
    public static void connect(InterModProcessEvent event) {
        event.getIMCStream("rf_routes_v1"::equals).forEach(message -> {
            try {
                @SuppressWarnings("unchecked")
                var accept = (Consumer<BiFunction<ServerLevel, long[], IntConsumer>>) message.messageSupplier().get();
                if (message.senderModId().equals("enderio")) {
                    accept.accept((level, route) -> enderObserver.observe(level, route, RfFlow.observeRoute(level, route)));
                } else {
                    accept.accept(RfFlow::observeRoute);
                }
            } catch (RuntimeException failure) {
                LogUtils.getLogger().warn("Invalid RF route bridge request from {}", message.senderModId(), failure);
            }
        });
    }
}
