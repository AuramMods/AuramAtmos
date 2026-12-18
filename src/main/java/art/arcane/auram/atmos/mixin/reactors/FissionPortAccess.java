package art.arcane.auram.atmos.mixin.reactors;

import nc.multiblock.fission.FissionPartBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "nc.multiblock.fission.SolidFissionLayout$Port", remap = false)
public interface FissionPortAccess {
    @Accessor("role") FissionPartBlock.Role auram$role();
    @Accessor("pos") BlockPos auram$pos();
    @Accessor("side") Direction auram$side();
    @Accessor("output") boolean auram$output();
}
