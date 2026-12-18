package art.arcane.auram.atmos.mixin.vapor;

import art.arcane.auram.atmos.compat.nomadictents.TentDimensions;
import art.arcane.auram.rf.client.RfFieldTexture;
import art.arcane.auram.ship.client.ShipFields;
import art.arcane.auram.tconstruct.client.TinkersFluidLightTexture;
import art.arcane.auram.vapor.client.VaporTexture;
import art.arcane.auram.weather.client.WeatherTexture;
import net.irisshaders.iris.gl.uniform.UniformHolder;
import net.irisshaders.iris.shaderpack.properties.PackDirectives;
import net.irisshaders.iris.uniforms.CommonUniforms;
import net.irisshaders.iris.uniforms.FrameUpdateNotifier;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static net.irisshaders.iris.gl.uniform.UniformUpdateFrequency.PER_FRAME;

@Mixin(value = CommonUniforms.class, remap = false)
abstract class IrisVaporUniformsMixin {
    @Inject(method = "generalCommonUniforms", at = @At("TAIL"))
    private static void auram$vaporUniforms(UniformHolder uniforms, FrameUpdateNotifier notifier,
                                            PackDirectives directives, CallbackInfo callback) {
        WeatherTexture.uniforms(uniforms);
        VaporTexture.uniforms(uniforms);
        ShipFields.uniforms(uniforms);
        RfFieldTexture.uniforms(uniforms);
        TinkersFluidLightTexture.uniforms(uniforms);
        uniforms.uniform1b(PER_FRAME, "auramTentInterior", () -> TentDimensions.isTent(Minecraft.getInstance().level));
    }
}
