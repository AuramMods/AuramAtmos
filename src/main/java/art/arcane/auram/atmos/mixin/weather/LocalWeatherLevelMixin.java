package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.atmos.compat.nomadictents.TentDimensions;
import art.arcane.auram.weather.OverworldWeather;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
abstract class LocalWeatherLevelMixin {
    @Inject(method = {"getRainLevel", "getThunderLevel"}, at = @At("HEAD"), cancellable = true)
    private void auram$clearWeatherInTents(float partialTick, CallbackInfoReturnable<Float> callback) {
        if (TentDimensions.isTent((Level) (Object) this)) {
            callback.setReturnValue(0.0f);
        }
    }

    @WrapOperation(method = "isRainingAt", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;isRaining()Z"))
    private boolean auram$rainAtPosition(Level level, Operation<Boolean> vanilla, BlockPos position) {
        if (level instanceof ServerLevel server && OverworldWeather.enabled(server)) {
            return OverworldWeather.precipitating(server, position);
        }
        return vanilla.call(level);
    }
}
