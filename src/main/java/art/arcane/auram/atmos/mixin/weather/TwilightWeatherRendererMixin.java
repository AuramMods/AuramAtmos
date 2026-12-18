package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.client.WeatherClient;
import art.arcane.auram.weather.client.WeatherTexture;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "twilightforest.client.renderer.TFWeatherRenderer", remap = false)
abstract class TwilightWeatherRendererMixin {
    @WrapOperation(method = "renderSnowAndRain", at = @At(value = "INVOKE", remap = true,
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
    private static float auram$renderLocalRain(ClientLevel level, float partialTick, Operation<Float> vanilla,
                                              @Local(argsOnly = true, ordinal = 0) double x,
                                              @Local(argsOnly = true, ordinal = 2) double z) {
        float rain = WeatherClient.vanillaPrecipitation(x, z);
        if (rain < 0) return vanilla.call(level, partialTick);
        // The renderer still adds Ur-Ghast rain and draws its separate progression effects.
        return WeatherTexture.rendersProceduralPrecipitation() ? 0 : rain;
    }

    @WrapOperation(method = "tickRain", at = @At(value = "INVOKE", remap = true,
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
    private static float auram$tickLocalRain(ClientLevel level, float partialTick, Operation<Float> vanilla,
                                            @Local(argsOnly = true) BlockPos camera) {
        float rain = WeatherClient.vanillaPrecipitation(camera.getX(), camera.getZ());
        return rain < 0 ? vanilla.call(level, partialTick) : rain;
    }
}
