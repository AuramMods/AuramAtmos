package art.arcane.auram.atmos.mixin.minecraft;

import art.arcane.auram.vapor.VaporDemonstrators;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
abstract class VaporSourceUpdateMixin {
    @Inject(method = "sendBlockUpdated", at = @At("TAIL"))
    private void auramAtmos$recordSourceChange(BlockPos pos, BlockState before, BlockState after, int flags, CallbackInfo ci) {
        if (before != after) {
            ServerLevel level = (ServerLevel) (Object) this;
            VaporDemonstrators.blockChanged(level, pos, before, after);
        }
    }
}
