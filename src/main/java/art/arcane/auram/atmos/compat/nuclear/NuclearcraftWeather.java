package art.arcane.auram.atmos.compat.nuclear;

import art.arcane.auram.atmos.mixin.nuclear.RadiationConfigAccess;
import art.arcane.auram.atmos.mixin.nuclear.RadiationEffectsAccess;
import art.arcane.auram.weather.OverworldWeather;
import nc.radiation.WorldRadiation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

public final class NuclearcraftWeather {
    private static final ThreadLocal<Boolean> READING_NATIVE = new ThreadLocal<>();

    private NuclearcraftWeather() {}

    public static double minimumHarmfulRate() {
        if (!RadiationConfigAccess.auram$spec().isLoaded() || !RadiationConfigAccess.auram$enabled().get()) return 0;
        double warning = RadiationEffectsAccess.auram$warningThreshold();
        if (RadiationConfigAccess.auram$fatal().get()) warning = Math.min(warning, 100);
        if (!Double.isFinite(warning)) return Double.POSITIVE_INFINITY;
        double dose = RadiationConfigAccess.auram$maxDose().get() * warning / 100;
        double decay = RadiationConfigAccess.auram$decay().get();
        int ticks = RadiationConfigAccess.auram$updateTicks().get();
        // Match the lowest sustained unshielded chunk rate that can build a harmful dose.
        double lostFraction = -Math.expm1(ticks * Math.log1p(-decay));
        return Math.max(1e-12, dose * lostFraction / ticks);
    }

    public static void capture(ServerLevel level, ChunkPos chunk, boolean loaded) {
        if (!RadiationConfigAccess.auram$spec().isLoaded() || !RadiationConfigAccess.auram$enabled().get()) return;
        double rate;
        READING_NATIVE.set(true);
        try {
            rate = WorldRadiation.rate(level, chunk.getMiddleBlockPosition(level.getMinBuildHeight()));
        } finally {
            READING_NATIVE.remove();
        }
        OverworldWeather.captureRadiation(level, chunk, rate, loaded);
    }

    public static double effectiveRate(ServerLevel level, BlockPos pos, double nativeRate) {
        if (READING_NATIVE.get() != null) return nativeRate;
        return Math.max(nativeRate, OverworldWeather.transportedRadiation(level, pos));
    }
}
