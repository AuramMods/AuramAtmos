package art.arcane.auram.atmos.compat.thaumcraft;

import com.leclowndu93150.thaumaturge.registry.TTAttachments;
import com.leclowndu93150.thaumaturge.state.AttachmentData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;

public final class ThaumcraftFlux {
    // Thaumaturge 1.1.17's AuraTickHandler uses these capacity multipliers to trigger rifts.
    private static final float[] LUNAR_CAPACITY = {1.15f, 1.05f, 1f, 0.95f, 0.85f, 0.95f, 1f, 1.05f};
    private static final float RIFT_THRESHOLD = 0.75f;
    private static final float DEPOSIT_FRACTION = 0.06f;
    // Thaumaturge transfers flux to neighbors above 5 flux at minimum.
    private static final float MAX_DEPOSIT = 4f;

    private ThaumcraftFlux() {}

    public static float capture(ServerLevel level, LevelChunk chunk) {
        return sample(level, chunk, 0f, false);
    }

    public static float settle(ServerLevel level, LevelChunk chunk, float airborne) {
        return sample(level, chunk, airborne, true);
    }

    private static float sample(ServerLevel level, LevelChunk chunk, float airborne, boolean settle) {
        var aura = AttachmentData.getExistingDataOrNull(chunk, TTAttachments.AURA);
        if (aura == null || !aura.isInitialized()) return Float.NaN;
        float threshold = aura.getBase() * LUNAR_CAPACITY[level.getMoonPhase()] * RIFT_THRESHOLD;
        var deposit = chunk.getCapability(FluxDeposit.capability()).orElse(null);
        float total = aura.getFlux();
        float nativeFlux = deposit == null ? total : deposit.nativeFlux(total);

        if (settle && deposit != null) {
            // Deposit only a small floor into the real aura. Store its attribution
            // with the chunk so the next weather reading still measures native flux.
            float floor = Math.round(Math.min(MAX_DEPOSIT, 2f * threshold * airborne * DEPOSIT_FRACTION) * 20f) / 20f;
            boolean changed = deposit.update(nativeFlux, floor);
            float effectiveFlux = nativeFlux + deposit.amount();
            if (changed || effectiveFlux != total) {
                aura.setFlux(effectiveFlux);
                chunk.setUnsaved(true);
            }
        }
        return threshold > 0f ? Math.max(0f, Math.min(1f, nativeFlux / (2f * threshold))) : 0f;
    }
}
