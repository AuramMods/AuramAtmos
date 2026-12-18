package art.arcane.auram.atmos.mixin.vapor;

import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.ship.client.ShipFields;
import art.arcane.auram.vapor.client.ShipVaporVolumes;
import com.google.common.collect.ImmutableList;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.irisshaders.iris.gl.shader.StandardMacros;
import net.irisshaders.iris.helpers.StringPair;
import net.minecraftforge.fml.loading.FMLLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Other mods return replacement lists from cancellable RETURN callbacks, which skip injectors placed after them.
// Applying first lets those callbacks start from Auram's list instead of discarding it.
@Mixin(value = StandardMacros.class, remap = false, priority = 900)
abstract class IrisVaporDefinesMixin {
    @ModifyReturnValue(method = "createStandardEnvironmentDefines", at = @At("RETURN"))
    private static ImmutableList<StringPair> auram$vaporDefine(ImmutableList<StringPair> defines) {
        var builder = ImmutableList.<StringPair>builder().addAll(defines)
                .add(new StringPair("AURAM_VAPOR_BACKEND", ""))
                .add(new StringPair("AURAM_FLUX_VAPOR_BACKEND", ""))
                .add(new StringPair("AURAM_FLUX_GAS_VAPOR", ""))
                .add(new StringPair("AURAM_VAPOR_RADIUS", Integer.toString(VoxelGrid.VAPOR_RADIUS)))
                .add(new StringPair("AURAM_RF_BACKEND", ""))
                .add(new StringPair("AURAM_LIGHT_BACKEND", ""))
                .add(new StringPair("AURAM_WEATHER_BACKEND", ""))
                .add(new StringPair("AURAM_WEATHER_DRAW_CULLING", ""))
                .add(new StringPair("AURAM_FLUX_BACKEND", ""));
        // Sable keeps moving grids in plot chunks. Ship fields light and fill them in their own frames.
        if (FMLLoader.getLoadingModList().getModFileById("sable") != null) {
            builder.add(new StringPair("AURAM_SHIP_FIELDS", ""))
                    .add(new StringPair("AURAM_SHIP_MAX", Integer.toString(ShipFields.MAX_SHIPS)))
                    .add(new StringPair("AURAM_SHIP_LPV_SIDE", Integer.toString(ShipFields.LIGHT_SIDE)))
                    .add(new StringPair("AURAM_SHIP_LPV_SLOTS", Integer.toString(ShipFields.LIGHT_SLOTS)))
                    .add(new StringPair("AURAM_SHIP_VAPOR_SIDE", Integer.toString(ShipVaporVolumes.SIDE)))
                    .add(new StringPair("AURAM_SHIP_VAPOR_SLOTS", Integer.toString(ShipVaporVolumes.SLOTS)));
        }
        // Oculus can load the shader pack before Forge constructs its runtime ModList.
        if (FMLLoader.getLoadingModList().getModFileById("tconstruct") != null) {
            builder.add(new StringPair("AURAM_TINKERS_FLUID_BACKEND", ""));
        }
        if (FMLLoader.getLoadingModList().getModFileById("derenderpatcher") != null) {
            builder.add(new StringPair("AURAM_DRACONIC_TOOL_CAPTURE", ""));
        }
        return builder.build();
    }
}
