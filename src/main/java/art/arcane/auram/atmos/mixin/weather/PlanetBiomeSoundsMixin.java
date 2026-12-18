package art.arcane.auram.atmos.mixin.weather;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "org.orecruncher.dsurround.processing.BiomeSoundHandler", remap = false)
abstract class PlanetBiomeSoundsMixin {
    @Inject(method = "doBiomeSounds", at = @At("HEAD"), cancellable = true)
    private void auram$quietPlanets(CallbackInfoReturnable<Boolean> result) {
        var level = Minecraft.getInstance().level;
        if (level != null && level.dimension().location().getNamespace().equals("ad_astra")) {
            result.setReturnValue(false);
        }
    }
}
