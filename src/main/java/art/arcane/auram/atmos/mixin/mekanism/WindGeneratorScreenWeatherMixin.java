package art.arcane.auram.atmos.mixin.mekanism;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import mekanism.api.math.FloatingLong;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "mekanism.generators.client.gui.GuiWindGenerator", remap = false)
abstract class WindGeneratorScreenWeatherMixin {
    @WrapOperation(method = {"lambda$addGuiElements$0", "lambda$addGuiElements$1"}, at = @At(value = "INVOKE",
            target = "Lmekanism/api/math/FloatingLong;multiply(Lmekanism/api/math/FloatingLong;)Lmekanism/api/math/FloatingLong;"),
            require = 2)
    private FloatingLong auram$showWindOutputWithZeroMinimum(FloatingLong minimum, FloatingLong multiplier,
                                                           Operation<FloatingLong> multiply) {
        return minimum.isZero() ? multiplier : multiply.call(minimum, multiplier);
    }
}
