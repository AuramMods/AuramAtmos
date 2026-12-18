package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.atmos.compat.nomadictents.TentDimensions;
import art.arcane.auram.weather.client.WeatherClient;
import art.arcane.auram.weather.client.WeatherTexture;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class ClientWeatherRendererMixin {
    @Shadow private ClientLevel level;

    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void auram$skipTentClouds(CallbackInfo callback) {
        if (TentDimensions.isTent(this.level)) callback.cancel();
    }

    @WrapOperation(method = "renderSnowAndRain", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
    private float auram$localPrecipitationVisual(ClientLevel level, float partialTick, Operation<Float> vanilla,
                                                LightTexture light, float tickFraction, double x, double y, double z) {
        if (WeatherTexture.discardsVanillaWeather()) return 0.0f;
        return auram$samplePrecipitation(level, partialTick, vanilla, x, z);
    }

    @ModifyArg(method = "renderSnowAndRain", index = 0, require = 4, expect = 4,
            slice = @Slice(from = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/LevelRenderer;RAIN_LOCATION:Lnet/minecraft/resources/ResourceLocation;"),
                    to = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/LevelRenderer;SNOW_LOCATION:Lnet/minecraft/resources/ResourceLocation;")),
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;color(FFFF)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private float auram$markVanillaRain(float red) {
        // The shared particle shader restores the red channel and tints only rain, even in mixed biomes.
        return WeatherTexture.marksVanillaRain() ? 0.99f : red;
    }

    @WrapOperation(method = "tickRain", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
    private float auram$localRainSound(ClientLevel level, float partialTick, Operation<Float> vanilla, Camera camera) {
        var position = camera.getPosition();
        return auram$samplePrecipitation(level, partialTick, vanilla, position.x, position.z);
    }

    private static float auram$samplePrecipitation(ClientLevel level, float partialTick, Operation<Float> vanilla,
                                                   double x, double z) {
        float local = WeatherClient.vanillaPrecipitation(x, z);
        return local < 0 ? vanilla.call(level, partialTick) : local;
    }
}
