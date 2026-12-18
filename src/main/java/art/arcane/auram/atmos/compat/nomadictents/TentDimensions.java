package art.arcane.auram.atmos.compat.nomadictents;

import net.minecraft.world.level.Level;

public final class TentDimensions {
    private TentDimensions() {}

    public static boolean isTent(Level level) {
        return level != null && level.dimension().location().getNamespace().equals("nomadictents");
    }
}
