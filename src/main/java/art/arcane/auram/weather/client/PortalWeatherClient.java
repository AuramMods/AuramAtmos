package art.arcane.auram.weather.client;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.field.PortalFieldNetwork;
import art.arcane.auram.field.PortalFieldNetwork.WeatherFrame;
import art.arcane.auram.field.PortalFieldNetwork.WeatherRegion;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

import java.util.HashMap;
import java.util.Map;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT)
public final class PortalWeatherClient {
    private static final Map<WeatherRegion, WeatherFrame> REGIONS = new HashMap<>();

    private PortalWeatherClient() {}

    public static WeatherFrame weather(WeatherRegion region) {
        return REGIONS.get(region);
    }

    private static void update(WeatherFrame frame) {
        if (frame.cells().length == 0) REGIONS.remove(frame.region());
        else REGIONS.put(frame.region(), frame);
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        REGIONS.clear();
    }

    @Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> PortalFieldNetwork.setWeatherReceiver(PortalWeatherClient::update));
        }
    }
}
