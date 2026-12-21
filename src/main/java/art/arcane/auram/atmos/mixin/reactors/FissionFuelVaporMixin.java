package art.arcane.auram.atmos.mixin.reactors;

import art.arcane.auram.vapor.FissionVapor;
import nc.multiblock.fission.FissionFuelCell;
import nc.multiblock.fission.SaltVessel;
import nc.multiblock.fission.SolidFissionController;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = {FissionFuelCell.class, SaltVessel.class}, remap = false)
public abstract class FissionFuelVaporMixin {
    @Shadow(remap = false) private SolidFissionController controller;

    @Inject(method = "burn", at = @At("RETURN"))
    private void auram$ventBurningFuel(CallbackInfo ci) {
        var cell = (BlockEntity) (Object) this;
        if (controller != null && cell.getLevel() instanceof ServerLevel level) {
            ((FissionVapor.Exhaust) (Object) controller).auram$ventFuel(level, cell.getBlockPos());
        }
    }
}
