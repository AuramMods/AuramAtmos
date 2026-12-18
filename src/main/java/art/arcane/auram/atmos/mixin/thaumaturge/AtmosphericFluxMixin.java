package art.arcane.auram.atmos.mixin.thaumaturge;

import art.arcane.auram.weather.OverworldWeather;
import com.leclowndu93150.thaumaturge.content.aura.AuraTickHandler;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = AuraTickHandler.class, remap = false)
abstract class AtmosphericFluxMixin {
    @Inject(method = "balanceChunk", at = @At("RETURN"))
    private static void auram$settleFlux(CallbackInfo ci, @Local(argsOnly = true) ServerLevel level,
                                         @Local(argsOnly = true) LevelChunk chunk) {
        OverworldWeather.settleFlux(level, chunk);
    }
}
