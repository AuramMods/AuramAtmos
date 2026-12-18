package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.client.AtmosphereAcoustics;
import art.arcane.auram.weather.client.AtmosphereStream;
import com.mojang.blaze3d.audio.Channel;
import net.minecraft.client.sounds.AudioStream;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Channel.class)
abstract class AtmosphereChannelMixin {
    @Shadow @Final private int source;

    @Inject(method = "attachBufferStream", at = @At("HEAD"))
    private void auram$claimAtmosphereSource(AudioStream stream, CallbackInfo callback) {
        if (stream instanceof AtmosphereStream atmosphere) AtmosphereAcoustics.bind(source, atmosphere);
    }

    @Inject(method = "attachBufferStream", at = @At("RETURN"))
    private void auram$startAtmosphereFade(AudioStream stream, CallbackInfo callback) {
        if (stream instanceof AtmosphereStream atmosphere) atmosphere.startFade();
    }

    @Inject(method = "updateStream", at = @At("HEAD"))
    private void auram$updateAtmosphereSource(CallbackInfo callback) {
        AtmosphereAcoustics.update(source);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void auram$releaseAtmosphereSource(CallbackInfo callback) {
        AtmosphereAcoustics.unbind(source);
    }
}
