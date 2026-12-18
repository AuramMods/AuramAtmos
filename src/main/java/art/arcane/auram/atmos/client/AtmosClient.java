package art.arcane.auram.atmos.client;

import art.arcane.auram.weather.WeatherRadarLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;

import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.ObjLongConsumer;
import java.util.function.Predicate;

public final class AtmosClient {
    public enum Lane { VAPOR, WEATHER }

    private static LongSupplier clock = () -> 0;
    private static ObjLongConsumer<Lane> timings = (lane, start) -> {};
    private static Predicate<WeatherRadarLayer> visibility = layer -> false;
    private static Function<BiomeManager, Function<BlockPos, Holder<Biome>>> sampler = manager -> manager::getBiome;

    private AtmosClient() {}

    public static void install(LongSupplier start, ObjLongConsumer<Lane> finish, Predicate<WeatherRadarLayer> canUse,
                               Function<BiomeManager, Function<BlockPos, Holder<Biome>>> rainSampler) {
        clock = start;
        timings = finish;
        visibility = canUse;
        sampler = rainSampler;
    }

    public static long start() { return clock.getAsLong(); }
    public static void finish(Lane lane, long start) { timings.accept(lane, start); }
    public static boolean canUse(WeatherRadarLayer layer) { return visibility.test(layer); }
    public static Function<BlockPos, Holder<Biome>> rainSampler(BiomeManager manager) { return sampler.apply(manager); }
}
