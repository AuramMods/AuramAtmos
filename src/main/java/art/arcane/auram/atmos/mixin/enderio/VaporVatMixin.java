package art.arcane.auram.atmos.mixin.enderio;

import art.arcane.auram.vapor.EnderIoVapor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.enderio.enderio.content.machines.vat.VatBlockEntity", remap = false)
abstract class VaporVatMixin {
    @Shadow private FluidStack pendingOutput;
    @Shadow public abstract boolean isActive();

    @Inject(method = "serverTick()V", at = @At("TAIL"))
    private void auram$emitWhileMixing(CallbackInfo callback) {
        if (pendingOutput.isEmpty() && isActive()) EnderIoVapor.operating((BlockEntity) (Object) this);
    }
}
