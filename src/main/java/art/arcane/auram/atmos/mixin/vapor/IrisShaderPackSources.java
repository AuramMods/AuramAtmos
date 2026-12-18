package art.arcane.auram.atmos.mixin.vapor;

import net.irisshaders.iris.shaderpack.ShaderPack;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.function.Function;

/** Reads the pack's preprocessed sources, with includes resolved and the player's options applied. */
@Mixin(value = ShaderPack.class, remap = false)
public interface IrisShaderPackSources {
    @Accessor("sourceProvider")
    Function<AbsolutePackPath, String> auram$sourceProvider();
}
