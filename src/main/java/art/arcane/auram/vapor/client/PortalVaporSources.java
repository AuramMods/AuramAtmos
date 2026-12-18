package art.arcane.auram.vapor.client;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.field.ClientFieldSources.Key;
import art.arcane.auram.field.PortalFieldNetwork;
import art.arcane.auram.field.PortalFieldNetwork.Region;
import art.arcane.auram.field.PortalFieldNetwork.VaporRoof;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT)
public final class PortalVaporSources {
    private static final int WAITING_PULSES = 32;
    private static final Map<Region, Scope> SCOPES = new HashMap<>();
    private static final Map<Region, VaporRoof> ROOFS = new HashMap<>();

    private PortalVaporSources() {}

    private static void update(PortalFieldNetwork.VaporFrame frame) {
        if (Minecraft.getInstance().level == null) return;
        var state = frame.state();
        var region = frame.region();
        if (state.initial() && state.changed().isEmpty() && state.pulses().isEmpty()) {
            SCOPES.remove(region);
            return;
        }
        var scope = SCOPES.computeIfAbsent(region, key -> new Scope());
        if (state.initial()) scope.sources.clear();
        for (var key : state.removed()) scope.sources.remove(key);
        for (var source : state.changed()) scope.sources.put(source.key(), VaporClient.vaporSource(source.emitter()));
        if (state.initial() || !state.changed().isEmpty() || !state.removed().isEmpty()) {
            scope.emitters = List.copyOf(scope.sources.values());
        }
        for (var pulse : state.pulses()) {
            if (scope.pulses.size() == WAITING_PULSES) scope.pulses.remove(0);
            scope.pulses.add(VaporClient.vaporSource(pulse));
        }
        if (scope.emitters.isEmpty() && scope.pulses.isEmpty()) SCOPES.remove(region);
    }

    static boolean hasSources(Region region) {
        var scope = SCOPES.get(region);
        return scope != null && (!scope.emitters.isEmpty() || !scope.pulses.isEmpty());
    }

    static List<VaporVolume.Source> emitters(Region region) {
        var scope = SCOPES.get(region);
        return scope == null ? List.of() : scope.emitters;
    }

    static List<VaporVolume.Source> takePulses(Region region) {
        var scope = SCOPES.get(region);
        if (scope == null || scope.pulses.isEmpty()) return List.of();
        var pulses = List.copyOf(scope.pulses);
        scope.pulses.clear();
        if (scope.emitters.isEmpty()) SCOPES.remove(region);
        return pulses;
    }

    static VaporRoof roof(Region region) {
        return ROOFS.get(region);
    }

    private static void updateRoof(VaporRoof roof) {
        if (roof.heights().length == 0) ROOFS.remove(roof.region());
        else ROOFS.put(roof.region(), roof);
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        SCOPES.clear();
        ROOFS.clear();
    }

    @Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> {
                PortalFieldNetwork.setVaporReceiver(PortalVaporSources::update);
                PortalFieldNetwork.setVaporRoofReceiver(PortalVaporSources::updateRoof);
            });
        }
    }

    private static final class Scope {
        private final Map<Key, VaporVolume.Source> sources = new LinkedHashMap<>();
        private final ArrayList<VaporVolume.Source> pulses = new ArrayList<>();
        private List<VaporVolume.Source> emitters = List.of();
    }
}
