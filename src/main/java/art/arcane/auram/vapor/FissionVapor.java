package art.arcane.auram.vapor;

import art.arcane.auram.atmos.AuramAtmos;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;

public final class FissionVapor {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(AuramAtmos.NAMESPACE, "fission");

    public interface Exhaust {
        void auram$ventFuel(ServerLevel level, BlockPos fuel);
    }

    private FissionVapor() {}

    public static boolean open(ServerLevel level, BlockPos outlet) {
        return VaporDemonstrators.open(level, outlet);
    }

    public static void emit(ServerLevel level, BlockPos fuel, BlockPos outlet, int ticks) {
        VaporSources.refresh(level, fuel, new VaporNetwork.Emitter(ID, outlet, 1.0f), ticks);
    }
}
