package art.arcane.auram.weather;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

record WeatherClimate(long a, long b, long c, long d) {
    static final String FIRST_SAMPLE = "auram:climate_nw";
    private static final String B = "auram:climate_sw";
    private static final String C = "auram:climate_ne";
    private static final String D = "auram:climate_se";
    private static final long SURFACE_KNOWN = 1L << 50;
    private static final long WATER = 1L << 51;
    private static final long OCEAN = 1L << 52;

    record BiomeSurface(Biome.ClimateSettings climate, boolean ocean) {
        static BiomeSurface from(Holder<Biome> biome) {
            var climate = biome.value().getModifiedClimateSettings();
            return new BiomeSurface(climate, isMildOcean(biome, climate.temperature()));
        }

        long pack(int y, boolean water) {
            return WeatherClimate.pack(y, climate.downfall(), climate.temperature(), climate.hasPrecipitation(), water, ocean);
        }
    }

    static WeatherClimate capture(ChunkAccess column) {
        var position = new BlockPos.MutableBlockPos();
        return new WeatherClimate(sample(column, position, 4, 4), sample(column, position, 4, 12),
                sample(column, position, 12, 4), sample(column, position, 12, 12));
    }

    private static long sample(ChunkAccess column, BlockPos.MutableBlockPos position, int x, int z) {
        // Surface height and quart biome come from this column, even before it can be looked up by the level.
        int y = column.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        var biome = column.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z));
        var chunk = column.getPos();
        boolean water = column.getFluidState(position.set(chunk.getBlockX(x), y, chunk.getBlockZ(z))).is(FluidTags.WATER);
        return BiomeSurface.from(biome).pack(y, water);
    }

    private static boolean isMildOcean(Holder<Biome> biome, float temperature) {
        // Vanilla's cold oceans share the temperate ocean's base temperature.
        return temperature >= 0.45f && biome.is(BiomeTags.IS_OCEAN)
                && !biome.is(Biomes.COLD_OCEAN) && !biome.is(Biomes.DEEP_COLD_OCEAN)
                && !biome.is(Biomes.FROZEN_OCEAN) && !biome.is(Biomes.DEEP_FROZEN_OCEAN);
    }

    static long pack(int y, float downfall, float temperature, boolean wet, boolean water, boolean ocean) {
        long packedDownfall = Math.round(Math.max(0, Math.min(1, downfall)) * 65535);
        long packedTemperature = Math.round(Math.max(-32, Math.min(31.999f, temperature)) * 1024) & 0xffff;
        return SURFACE_KNOWN | (water ? WATER : 0) | (ocean ? OCEAN : 0) | 1L << 49 | (wet ? 1L << 48 : 0)
                | packedTemperature << 32 | packedDownfall << 16 | (y & 0xffffL);
    }

    static boolean hasSurfaceData(long sample) {
        return (sample & SURFACE_KNOWN) != 0;
    }

    static WeatherClimate load(WeatherRegionStore.Region region, int slot) {
        long first = region.get(FIRST_SAMPLE, slot, 0);
        return first == 0 ? null : new WeatherClimate(first, region.get(B, slot, 0),
                region.get(C, slot, 0), region.get(D, slot, 0));
    }

    void save(WeatherRegionStore.Region region, int slot) {
        region.put(FIRST_SAMPLE, slot, a, 0);
        region.put(B, slot, b, 0);
        region.put(C, slot, c, 0);
        region.put(D, slot, d, 0);
    }

    WeatherModel.Climate average() {
        return new WeatherModel.Climate((downfall(a) + downfall(b) + downfall(c) + downfall(d)) * 0.25f,
                (temperature(a) + temperature(b) + temperature(c) + temperature(d)) * 0.25f,
                fraction(1L << 48), fraction(WATER), fraction(OCEAN));
    }

    private static float downfall(long sample) {
        return ((sample >>> 16) & 0xffff) / 65535f;
    }

    private static float temperature(long sample) {
        int height = (short) sample;
        return (short) (sample >>> 32) / 1024f - Math.max(0, height - 80) * 0.00125f;
    }

    private float fraction(long flag) {
        return (Long.bitCount(a & flag) + Long.bitCount(b & flag)
                + Long.bitCount(c & flag) + Long.bitCount(d & flag)) * 0.25f;
    }
}
