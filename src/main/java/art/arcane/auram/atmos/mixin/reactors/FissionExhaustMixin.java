package art.arcane.auram.atmos.mixin.reactors;

import art.arcane.auram.vapor.FissionVapor;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import nc.multiblock.fission.FissionPartBlock;
import nc.multiblock.fission.SolidFissionController;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.ArrayList;
import java.util.List;

@Mixin(value = SolidFissionController.class, remap = false)
public abstract class FissionExhaustMixin implements FissionVapor.Exhaust {
    @Unique private List<BlockPos> auram$outlets = List.of();

    @ModifyExpressionValue(method = "refresh", at = @At(value = "INVOKE",
            target = "Lnc/multiblock/fission/SolidFissionLayout;ports()Ljava/util/List;"))
    private List<?> auram$locateExhaust(List<?> ports) {
        var outlets = new ArrayList<BlockPos>();
        for (Object value : ports) {
            var port = (FissionPortAccess) value;
            if (port.auram$output() && port.auram$role() == FissionPartBlock.Role.VENT) {
                outlets.add(port.auram$pos().relative(port.auram$side()));
            }
        }
        auram$outlets = List.copyOf(outlets);
        return ports;
    }

    @Override
    public void auram$ventFuel(ServerLevel level, BlockPos fuel) {
        BlockPos nearest = null;
        double distance = Double.POSITIVE_INFINITY;
        for (var outlet : auram$outlets) {
            double candidate = outlet.distSqr(fuel);
            if (candidate < distance && FissionVapor.open(level, outlet)) {
                nearest = outlet;
                distance = candidate;
            }
        }
        if (nearest == null) {
            var controller = (SolidFissionController) (Object) this;
            var bounds = controller.computerBounds();
            if (bounds == null) return;
            nearest = controller.getBlockPos().relative(bounds.outward(controller.getBlockPos()));
            if (!FissionVapor.open(level, nearest)) return;
        }
        FissionVapor.emit(level, fuel, nearest, 1);
    }
}
