package art.arcane.auram.atmos.mixin.reactors;

import it.zerono.mods.extremereactors.gamecontent.multiblock.reactor.part.ReactorFuelRodEntity;
import nc.radiation.ChunkRadiationSource;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = ReactorFuelRodEntity.class, remap = false)
public abstract class FuelRodRadiationMixin implements ChunkRadiationSource {
    @Override
    public double radiationEmission() {
        var rod = (ReactorFuelRodEntity) (Object) this;
        var reactor = rod.getMultiblockController().orElse(null);
        if (!rod.isLinked() || reactor == null || !reactor.isAssembled()
                || !reactor.isMachineActive() || reactor.getFuelContainer().getFuelAmount() <= 0) return 0;
        return 0.000020 * (100 - rod.getControlRodInsertionRatio()) / 100.0;
    }
}
