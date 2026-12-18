package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.OverworldWeather;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerLevel.class)
abstract class LocalWeatherServerMixin {
    @WrapOperation(method = "tickChunk", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;isRaining()Z"))
    private boolean auram$precipitationInColumn(ServerLevel level, Operation<Boolean> vanilla,
                                                LevelChunk chunk, int randomTickSpeed) {
        return OverworldWeather.enabled(level) ? OverworldWeather.precipitating(level, chunk.getPos())
                : vanilla.call(level);
    }

    @WrapOperation(method = "tickChunk", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;isThundering()Z"))
    private boolean auram$stormInColumn(ServerLevel level, Operation<Boolean> vanilla,
                                        LevelChunk chunk, int randomTickSpeed) {
        return OverworldWeather.enabled(level) ? OverworldWeather.storm(level, chunk.getPos()) : vanilla.call(level);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;resetWeatherCycle()V"))
    private void auram$keepStormThroughSleep(ServerLevel level, Operation<Void> vanilla) {
        if (!OverworldWeather.enabled(level)) {
            vanilla.call(level);
        }
    }
}
