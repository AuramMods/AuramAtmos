package art.arcane.auram.atmos.mixin.soundphysics;

import art.arcane.auram.weather.client.AtmosphereAcoustics;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import static org.lwjgl.openal.EXTEfx.AL_AIR_ABSORPTION_FACTOR;

@Pseudo
@Mixin(targets = "com.sonicether.soundphysics.SoundPhysics", remap = false)
abstract class AtmosphereOverrideMixin {
    @Shadow
    public static void setEnvironment(int source, float wetNear, float wetRoom, float wetHall, float wetFar,
                                      float nearCutoff, float roomCutoff, float hallCutoff, float farCutoff,
                                      float cutoff, float gain) {
        throw new AssertionError();
    }

    @Inject(method = "<clinit>", at = @At("TAIL"))
    private static void auram$installAtmosphereEffects(CallbackInfo callback) {
        AtmosphereAcoustics.backend(AtmosphereOverrideMixin::setEnvironment);
    }

    @Inject(method = "processSound(IDDDLnet/minecraft/sounds/SoundSource;Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/world/phys/Vec3;",
            at = @At("HEAD"), cancellable = true)
    private static void auram$keepManagedAcoustics(int source, double sourceX, double sourceY, double sourceZ,
                                                  SoundSource category, ResourceLocation id, boolean reverbOnly,
                                                  CallbackInfoReturnable<Vec3> callback) {
        if (AtmosphereAcoustics.owns(source)) callback.setReturnValue(null);
    }

    @WrapOperation(method = "setEnvironment", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/openal/AL11;alSourcef(IIF)V"))
    private static void auram$disableExtraAirAbsorption(int source, int parameter, float value,
                                                        Operation<Void> setSource) {
        setSource.call(source, parameter, parameter == AL_AIR_ABSORPTION_FACTOR && AtmosphereAcoustics.owns(source)
                ? 0f : value);
    }
}
