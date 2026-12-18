package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.client.WeatherClient;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Pseudo
@Mixin(targets = "com.duffopuffo.weatherglass.client.FilmSprites", remap = false)
abstract class WeatherGlassFilmsMixin {
    @Unique private static WeatherClient.LocalWeather auram$weather;

    @Inject(method = "tick", at = @At("HEAD"), require = 1)
    private static void auram$sampleWindowWeather(Minecraft client, CallbackInfo callback) {
        auram$weather = WeatherClient.glassWeather(client);
    }

    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE", remap = true,
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"), require = 2)
    private static float auram$localSnowAndFrost(float vanilla) {
        return auram$weather == null ? vanilla : auram$weather.snow();
    }

    @ModifyArgs(method = "tick", at = @At(value = "INVOKE",
            target = "Lcom/duffopuffo/weatherglass/client/RainSurface;tick(FFI[F[FI)Z"), require = 2)
    private static void auram$rainOnSidesAndTop(Args args) {
        if (auram$weather == null) return;
        if (auram$weather.rainOnGlass()) {
            args.set(0, 1f);
        } else {
            args.set(1, 0f);
        }
    }

    @ModifyArg(method = "tick", index = 2, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lcom/duffopuffo/weatherglass/client/FilmSprites;show(Lnet/minecraft/client/Minecraft;IZ)V"), require = 1)
    private static boolean auram$hideResidualRain(boolean shown) {
        return shown && (auram$weather == null || auram$weather.rainOnGlass());
    }

    @ModifyExpressionValue(method = "updateDust", at = {
            @At(value = "INVOKE", remap = true, target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"),
            @At(value = "INVOKE", remap = true, target = "Lnet/minecraft/client/multiplayer/ClientLevel;getThunderLevel(F)F")
    }, require = 2)
    private static float auram$localSandstorm(float vanilla) {
        return auram$weather == null ? vanilla : auram$weather.dust();
    }
}
