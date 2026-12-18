package art.arcane.auram.atmos.mixin.weather;

import art.arcane.auram.weather.client.RainAudio;
import net.irisshaders.iris.Iris;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Iris.class, remap = false)
abstract class IrisRainAudioMixin {
    @Inject(method = "loadShaderpack", at = @At("RETURN"))
    private static void auram$updateRainCeiling(CallbackInfo callback) {
        String name = Iris.getCurrentPackName();
        var pack = Iris.getCurrentPack().orElse(null);
        String height = null;
        if (pack != null && ("AuramBliss".equalsIgnoreCase(name) || "AuramBliss.zip".equalsIgnoreCase(name))) {
            var options = pack.getShaderPackOptions().getOptionValues();
            var keys = options.getOptionSet();
            if (keys.isBooleanOption("VOLUMETRIC_CLOUDS") && options.getBooleanValueOrDefault("VOLUMETRIC_CLOUDS")
                    && keys.isBooleanOption("CloudLayer0") && options.getBooleanValueOrDefault("CloudLayer0")
                    && keys.getStringOptions().containsKey("CloudLayer0_height")) {
                height = options.getStringValueOrDefault("CloudLayer0_height");
            }
        }
        RainAudio.setCloudLayerHeight(height);
    }
}
