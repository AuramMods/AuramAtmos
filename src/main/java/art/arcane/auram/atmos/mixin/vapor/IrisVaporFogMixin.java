package art.arcane.auram.atmos.mixin.vapor;

import art.arcane.auram.field.client.FieldInterestClient;
import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.ship.client.ShipFields;
import art.arcane.auram.vapor.client.VaporAtmosphere;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.texture.CustomTextureData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Iris.class, remap = false)
abstract class IrisVaporFogMixin {
    @Inject(method = "loadShaderpack", at = @At("RETURN"))
    private static void auram$readVaporFog(CallbackInfo callback) {
        var pack = Iris.getCurrentPack().orElse(null);
        if (pack == null) {
            FieldInterestClient.configure(false, false, false);
            VaporAtmosphere.clearBliss();
            return;
        }
        var options = pack.getShaderPackOptions();
        var keys = options.getOptionSet();
        var values = options.getOptionValues();
        var vapor = keys.isBooleanOption("VOLUMETRIC_VAPOR") && keys.isBooleanOption("TOGGLE_VL_FOG")
                && values.getBooleanValueOrDefault("VOLUMETRIC_VAPOR") && values.getBooleanValueOrDefault("TOGGLE_VL_FOG");
        var rf = keys.isBooleanOption("RF_FLOW_STREAKS") && values.getBooleanValueOrDefault("RF_FLOW_STREAKS");
        var light = keys.isBooleanOption("LPV_ENABLED") && values.getBooleanValueOrDefault("LPV_ENABLED");
        FieldInterestClient.configure(vapor, rf, light);
        int range = VoxelGrid.VAPOR_RADIUS;
        if (vapor && keys.getStringOptions().containsKey("VAPOR_RENDER_RANGE")) {
            try {
                range = Integer.parseInt(values.getStringValueOrDefault("VAPOR_RENDER_RANGE"));
            } catch (NumberFormatException ignored) {
                // Other packs may use a symbolic range instead of a block count.
            }
        }
        ShipFields.setVaporRange(range);
        if (!vapor) {
            VaporAtmosphere.clearBliss();
            return;
        }
        var noise = pack.getCustomNoiseTexture().orElse(null);
        byte[] png = noise instanceof CustomTextureData.PngData image ? image.getContent() : null;
        VaporAtmosphere.updateBliss(
                name -> keys.getStringOptions().containsKey(name) ? values.getStringValueOrDefault(name) : null,
                name -> keys.isBooleanOption(name) && values.getBooleanValueOrDefault(name), png);
    }
}
