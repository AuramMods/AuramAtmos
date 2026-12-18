package art.arcane.auram.atmos.mixin.immersiveengineering;

import art.arcane.auram.weather.OverworldWeather;
import art.arcane.auram.weather.WindPower;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "blusunrize.immersiveengineering.common.blocks.wooden.WindmillBlockEntity", remap = false)
abstract class WindmillWeatherMixin {
    @Unique private long auram$nextWindSample;
    @Unique private float auram$windPower = WindPower.UNAVAILABLE;

    @Inject(method = "tickServer", at = @At("HEAD"))
    private void auram$sampleWind(CallbackInfo ci) {
        var mill = (BlockEntity) (Object) this;
        if (!(mill.getLevel() instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        if (now < auram$nextWindSample) return;
        var pos = mill.getBlockPos();
        auram$nextWindSample = WindPower.nextSample(now, pos.hashCode());
        float next = WindPower.roundPositive(OverworldWeather.windPower(level, pos), 128);
        if (next != auram$windPower) {
            auram$windPower = next;
            var state = mill.getBlockState();
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        }
    }

    // Replace the stock rain and thunder reductions with the same wind scale on both sides.
    @WrapOperation(method = "getActualTurnSpeed", at = {
            @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;isRaining()Z", remap = true),
            @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;isThundering()Z", remap = true)
    }, require = 2)
    private boolean auram$usePeakWindBaseline(Level level, Operation<Boolean> vanilla) {
        return auram$windPower != WindPower.UNAVAILABLE || vanilla.call(level);
    }

    @ModifyReturnValue(method = "getActualTurnSpeed", at = @At("RETURN"))
    private double auram$scaleRotation(double vanilla) {
        return auram$windPower == WindPower.UNAVAILABLE ? vanilla : vanilla * auram$windPower;
    }

    @Inject(method = "writeCustomNBT", at = @At("TAIL"))
    private void auram$writeWind(CompoundTag tag, boolean packet, CallbackInfo ci) {
        if (packet && auram$windPower != WindPower.UNAVAILABLE) tag.putFloat(WindPower.SYNC_KEY, auram$windPower);
    }

    @Inject(method = "readCustomNBT", at = @At("TAIL"))
    private void auram$readWind(CompoundTag tag, boolean packet, CallbackInfo ci) {
        if (packet) auram$windPower = tag.contains(WindPower.SYNC_KEY, Tag.TAG_FLOAT)
                ? tag.getFloat(WindPower.SYNC_KEY) : WindPower.UNAVAILABLE;
    }
}
