package art.arcane.auram.atmos.mixin.create;

import art.arcane.auram.weather.OverworldWeather;
import art.arcane.auram.weather.WindPower;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "com.simibubi.create.content.contraptions.bearing.WindmillBearingBlockEntity", remap = false)
abstract class WindmillWeatherMixin {
    @Shadow protected float lastGeneratedSpeed;
    @Shadow public abstract float getGeneratedSpeed();
    @Shadow public abstract void updateGeneratedRotation();

    @Unique private long auram$nextWindSample;
    @Unique private float auram$windPower = WindPower.UNAVAILABLE;

    @Inject(method = "tick", at = @At("HEAD"))
    private void auram$updateWithWind(CallbackInfo ci) {
        var mill = (BlockEntity) (Object) this;
        if (!(mill.getLevel() instanceof ServerLevel level)) return;
        long now = level.getGameTime();
        if (now < auram$nextWindSample) return;
        var pos = mill.getBlockPos();
        auram$nextWindSample = WindPower.nextSample(now, pos.hashCode());
        boolean wasWeatherDriven = auram$windPower != WindPower.UNAVAILABLE;
        auram$windPower = OverworldWeather.windPower(level, pos);
        boolean weatherDriven = auram$windPower != WindPower.UNAVAILABLE;
        float generated = getGeneratedSpeed();
        if (generated != lastGeneratedSpeed || generated != 0 && wasWeatherDriven != weatherDriven) {
            updateGeneratedRotation();
        }
    }

    // The first two returns are the stopped and cached speeds and must not be scaled again.
    @ModifyReturnValue(method = "getGeneratedSpeed", at = @At(value = "RETURN", ordinal = 2))
    private float auram$scaleWindmillSpeed(float vanilla) {
        if (auram$windPower == WindPower.UNAVAILABLE) return vanilla;
        // Avoid rebuilding kinetic networks for sub-eighth-RPM changes in the wind.
        float speed = WindPower.roundPositive(Math.abs(vanilla) * auram$windPower, 8);
        return speed == 0 ? 0 : Math.copySign(speed, vanilla);
    }

    @Inject(method = "write", at = @At("TAIL"))
    private void auram$writeWind(CompoundTag tag, boolean packet, CallbackInfo ci) {
        if (packet && auram$windPower != WindPower.UNAVAILABLE) tag.putFloat(WindPower.SYNC_KEY, auram$windPower);
    }

    @Inject(method = "read", at = @At("TAIL"))
    private void auram$readWind(CompoundTag tag, boolean packet, CallbackInfo ci) {
        if (packet) auram$windPower = tag.contains(WindPower.SYNC_KEY, Tag.TAG_FLOAT)
                ? tag.getFloat(WindPower.SYNC_KEY) : WindPower.UNAVAILABLE;
    }
}
