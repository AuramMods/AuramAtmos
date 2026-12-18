package art.arcane.auram.atmos.mixin.mekanism;

import art.arcane.auram.weather.OverworldWeather;
import art.arcane.auram.weather.WindPower;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import mekanism.api.math.FloatingLong;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "mekanism.generators.common.tile.TileEntityWindGenerator", remap = false)
abstract class WindGeneratorWeatherMixin {
    @Inject(method = "getMultiplier", at = @At(value = "INVOKE",
            target = "Lmekanism/api/math/FloatingLong;subtract(Lmekanism/api/math/FloatingLong;)Lmekanism/api/math/FloatingLong;"),
            cancellable = true)
    private void auram$windInsteadOfAltitude(CallbackInfoReturnable<FloatingLong> result,
                                            @Local(name = "minG") FloatingLong minimum,
                                            @Local(name = "maxG") FloatingLong peak) {
        // Mekanism's rotor clearance and sky check have already passed.
        var machine = (BlockEntity) (Object) this;
        float wind = OverworldWeather.windPower(machine.getLevel(), machine.getBlockPos());
        if (wind != WindPower.UNAVAILABLE) {
            FloatingLong generation = peak.multiply(wind);
            result.setReturnValue(minimum.isZero() ? generation : generation.divide(minimum));
        }
    }

    @WrapOperation(method = "onUpdateServer", at = @At(value = "INVOKE",
            target = "Lmekanism/api/math/FloatingLong;multiply(Lmekanism/api/math/FloatingLong;)Lmekanism/api/math/FloatingLong;"))
    private FloatingLong auram$generateWithZeroConfiguredMinimum(FloatingLong minimum, FloatingLong multiplier,
                                                                Operation<FloatingLong> multiply) {
        var machine = (BlockEntity) (Object) this;
        return minimum.isZero() && OverworldWeather.enabled(machine.getLevel())
                ? multiplier : multiply.call(minimum, multiplier);
    }
}
