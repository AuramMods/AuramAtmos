package art.arcane.auram.atmos.mixin.nuclear;

import art.arcane.auram.atmos.compat.nuclear.NuclearcraftWeather;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import nc.radiation.WorldRadiation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = WorldRadiation.class, remap = false)
abstract class WorldRadiationMixin {
    @Inject(method = "addLeak", at = @At("RETURN"))
    private static void auram$leak(ServerLevel level, BlockPos pos, double rate, CallbackInfo info) {
        if (rate > 0 && level.hasChunkAt(pos)) NuclearcraftWeather.capture(level, new ChunkPos(pos), true);
    }

    @Inject(method = "setChunkRate", at = @At("RETURN"))
    private static void auram$updated(ServerLevel level, ChunkPos chunk, double rate, CallbackInfo info) {
        if (level.hasChunk(chunk.x, chunk.z)) NuclearcraftWeather.capture(level, chunk, true);
    }

    @ModifyExpressionValue(method = "rate", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/Long2DoubleOpenHashMap;get(J)D"))
    private static double auram$applyTransport(double reading, ServerLevel level, BlockPos pos) {
        return NuclearcraftWeather.effectiveRate(level, pos, reading);
    }

    @ModifyArg(method = "sample", index = 1, at = @At(value = "INVOKE",
            target = "Lnc/radiation/MobRadiation;tick(Lnet/minecraft/world/entity/Mob;DD)V"))
    private static double auram$applyMobExposure(double reading, @Local(argsOnly = true) ServerLevel level,
                                                  @Local Mob mob) {
        return NuclearcraftWeather.effectiveRate(level, mob.blockPosition(), reading);
    }

    @ModifyArg(method = "sample", index = 2, at = @At(value = "INVOKE",
            target = "Lnc/radiation/RadiationTerrain;apply(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/LevelChunk;DLnet/minecraft/util/RandomSource;)V"))
    private static double auram$applyTerrainExposure(double reading, @Local(argsOnly = true) ServerLevel level,
                                                      @Local(argsOnly = true) LevelChunk chunk) {
        return NuclearcraftWeather.effectiveRate(level, chunk.getPos().getMiddleBlockPosition(level.getMinBuildHeight()), reading);
    }

    @Inject(method = "spread", at = @At("RETURN"))
    private static void auram$captureSample(CallbackInfo ci, @Local(argsOnly = true) LevelChunk chunk) {
        NuclearcraftWeather.capture((ServerLevel) chunk.getLevel(), chunk.getPos(), true);
    }
}
