package art.arcane.auram.atmos.mixin.nuclear;

import nc.radiation.RadiationEffects;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = RadiationEffects.class, remap = false)
public interface RadiationEffectsAccess {
    @Invoker("warningThreshold")
    static double auram$warningThreshold() {
        throw new AssertionError();
    }
}
