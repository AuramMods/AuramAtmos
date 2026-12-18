package art.arcane.auram.atmos.mixin.reactors;

import art.arcane.auram.vapor.FissionVapor;
import it.zerono.mods.extremereactors.gamecontent.multiblock.reactor.MultiblockReactor;
import it.zerono.mods.extremereactors.gamecontent.multiblock.reactor.part.ReactorControlRodEntity;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(value = MultiblockReactor.class, remap = false)
public abstract class ReactorVaporMixin {
    @Shadow @Final private List<ReactorControlRodEntity> _attachedControlRods;

    @Inject(method = "updateServer", at = @At("RETURN"))
    private void auram$ventRods(CallbackInfoReturnable<Boolean> ci) {
        var reactor = (MultiblockReactor) (Object) this;
        if (!reactor.isMachineActive() || reactor.getFuelContainer().getFuelAmount() <= 0
                || !(reactor.getWorld() instanceof ServerLevel level) || (level.getGameTime() & 3) != 0) return;
        int length = reactor.getFuelRodsLayout().getRodLength();
        for (var control : _attachedControlRods) {
            if (control.getInsertionRatio() >= 100) continue;
            var outward = control.getOutwardDirection().orElse(null);
            if (outward == null) continue;
            var pos = control.getBlockPos();
            var outlet = pos.relative(outward);
            if (!FissionVapor.open(level, outlet)) continue;
            for (int index = 1; index <= length; index++) {
                FissionVapor.emit(level, pos.relative(outward.getOpposite(), index), outlet, 4);
            }
        }
    }
}
