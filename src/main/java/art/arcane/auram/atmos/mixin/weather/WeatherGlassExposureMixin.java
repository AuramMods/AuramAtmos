package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.WeatherNetwork;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "com.duffopuffo.weatherglass.client.RainExposure", remap = false)
abstract class WeatherGlassExposureMixin {
    @ModifyExpressionValue(method = {"check", "rainsOnTop"}, at = @At(value = "INVOKE", remap = true,
            target = "Lnet/minecraft/world/level/biome/Biome;getPrecipitationAt(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/biome/Biome$Precipitation;"), require = 2)
    private static Biome.Precipitation auram$exposeGlassToSand(Biome.Precipitation precipitation) {
        var level = Minecraft.getInstance().level;
        return level != null && WeatherNetwork.isDustDimension(level.dimension()) ? Biome.Precipitation.NONE : precipitation;
    }
}
