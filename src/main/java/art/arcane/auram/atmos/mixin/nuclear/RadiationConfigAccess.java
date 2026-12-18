package art.arcane.auram.atmos.mixin.nuclear;

import nc.radiation.RadiationConfig;
import net.minecraftforge.common.ForgeConfigSpec;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = RadiationConfig.class, remap = false)
public interface RadiationConfigAccess {
    @Accessor("SPEC")
    static ForgeConfigSpec auram$spec() {
        throw new AssertionError();
    }

    @Accessor("ENABLED")
    static ForgeConfigSpec.BooleanValue auram$enabled() {
        throw new AssertionError();
    }

    @Accessor("MAX_DOSE")
    static ForgeConfigSpec.DoubleValue auram$maxDose() {
        throw new AssertionError();
    }

    @Accessor("DECAY")
    static ForgeConfigSpec.DoubleValue auram$decay() {
        throw new AssertionError();
    }

    @Accessor("UPDATE_TICKS")
    static ForgeConfigSpec.IntValue auram$updateTicks() {
        throw new AssertionError();
    }

    @Accessor("FATAL")
    static ForgeConfigSpec.BooleanValue auram$fatal() {
        throw new AssertionError();
    }
}
