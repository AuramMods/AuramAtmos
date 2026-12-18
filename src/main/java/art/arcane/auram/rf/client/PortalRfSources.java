package art.arcane.auram.rf.client;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.field.PortalFieldNetwork;
import art.arcane.auram.rf.RfFlow;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sparse destination sources kept separate from the camera's RF field. */
@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT)
public final class PortalRfSources {
    private static final Map<PortalFieldNetwork.Region, Scope> SCOPES = new HashMap<>();

    private PortalRfSources() {}

    private static void update(PortalFieldNetwork.RfFrame frame) {
        if (Minecraft.getInstance().level == null) return;
        var state = frame.state();
        var region = frame.region();
        var scope = SCOPES.get(region);
        if (state.initial()) {
            if (state.changed().isEmpty()) {
                SCOPES.remove(region);
                return;
            }
            scope = new Scope();
            SCOPES.put(region, scope);
        }
        if (scope == null) return;
        for (var edge : state.removed()) scope.edges.remove(edge);
        for (var sample : state.changed()) scope.edges.put(sample.edge(), sample);
        scope.samples = List.copyOf(scope.edges.values());
    }

    static List<RfFlow.Sample> samples(PortalFieldNetwork.Region region) {
        var scope = SCOPES.get(region);
        return scope == null ? List.of() : scope.samples;
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        SCOPES.clear();
    }

    @Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
    public static final class Setup {
        @SubscribeEvent
        public static void setup(FMLClientSetupEvent event) {
            event.enqueueWork(() -> PortalFieldNetwork.setRfReceiver(PortalRfSources::update));
        }
    }

    private static final class Scope {
        private final Map<RfFlow.Edge, RfFlow.Sample> edges = new LinkedHashMap<>();
        private List<RfFlow.Sample> samples = List.of();
    }
}
