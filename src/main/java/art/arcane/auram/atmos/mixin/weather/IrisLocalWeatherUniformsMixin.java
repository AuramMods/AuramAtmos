package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.client.WeatherClient;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.uniforms.CommonUniforms;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = CommonUniforms.class, remap = false)
abstract class IrisLocalWeatherUniformsMixin {
    @Inject(method = "getRainStrength", at = @At("HEAD"), cancellable = true)
    private static void auram$localRainStrength(CallbackInfoReturnable<Float> callback) {
        if (!"AuramBliss".equals(Iris.getCurrentPackName())) return;
        if (WeatherClient.hasDustWeather()) {
            callback.setReturnValue(0f);
        } else if (WeatherClient.hasWeather()) {
            var camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            callback.setReturnValue(WeatherClient.shaderPrecipitation(camera.x, camera.z));
        }
    }
}
