package art.arcane.auram.atmos.mixin;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.util.List;
import java.util.Set;

public final class AtmosMixinPlugin implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String hook = mixinClassName.substring(getClass().getPackageName().length() + 1);
        if (hook.startsWith("minecraft.") || hook.startsWith("forge.")) return true;
        try {
            var provider = MixinService.getService().getBytecodeProvider();
            if (hook.startsWith("nuclear.")) {
                provider.getClassNode("nc.NuclearCraft");
                provider.getClassNode("art.arcane.adapt.api.AdaptApi");
            } else if (hook.equals("reactors.FuelRodRadiationMixin")) {
                provider.getClassNode("nc.radiation.ChunkRadiationSource");
            } else if (hook.startsWith("vapor.") || hook.startsWith("weather.Iris") || hook.equals("weather.AtumStormFogMixin")) {
                provider.getClassNode("net.irisshaders.iris.api.v0.IrisApi");
            } else if (hook.equals("tconstruct.BlissCastingPreviewMixin")) {
                provider.getClassNode("net.irisshaders.iris.uniforms.CapturedRenderingState");
            } else if (hook.startsWith("tconstruct.")) {
                provider.getClassNode("slimeknights.tconstruct.smeltery.block.entity.HeaterBlockEntity");
            } else if (hook.startsWith("mekanism.Rf")) {
                provider.getClassNode("mekanism.common.content.network.EnergyNetwork");
            } else if (hook.startsWith("thaumaturge.") && hook.endsWith("VaporMixin")) {
                provider.getClassNode("com.leclowndu93150.thaumaturge.content.crucible.BlockEntityCrucible");
            }
            if (!targetClassName.startsWith("net.minecraft.") && !targetClassName.startsWith("com.mojang.")) {
                provider.getClassNode(targetClassName);
            }
            return true;
        } catch (ClassNotFoundException missing) {
            return false;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read dependencies of " + hook, failure);
        }
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String name, ClassNode target, String mixin, IMixinInfo info) {}
    @Override public void postApply(String name, ClassNode target, String mixin, IMixinInfo info) {}
}
