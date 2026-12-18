package art.arcane.auram.weather;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraftforge.common.MinecraftForge;

import java.util.List;
import java.util.function.Consumer;

final class StormFlashScheduler {
    private static final int CELL_CHUNKS = StormFlash.CELL_CHUNKS;
    private static final int CELL_BLOCKS = CELL_CHUNKS * 16;
    private final LongOpenHashSet visited = new LongOpenHashSet();

    @FunctionalInterface
    interface Precipitation {
        float at(int chunkX, int chunkZ);
    }

    record View(ServerPlayer player, int minX, int minZ, int maxX, int maxZ) {
        View(ServerPlayer player, int radius) {
            this(player, minCell(player.chunkPosition().x, radius), minCell(player.chunkPosition().z, radius),
                    maxCell(player.chunkPosition().x, radius), maxCell(player.chunkPosition().z, radius));
        }

        static int minCell(int chunk, int radius) {
            return Math.floorDiv(chunk - radius, CELL_CHUNKS) - 1;
        }

        static int maxCell(int chunk, int radius) {
            return Math.floorDiv(chunk + radius, CELL_CHUNKS) + 1;
        }

        boolean sees(int cellX, int cellZ) {
            return cellX >= minX && cellX <= maxX && cellZ >= minZ && cellZ <= maxZ;
        }
    }

    void tick(ServerLevel level, WeatherSimulation simulation, List<ServerPlayer> players, int radius) {
        var dimension = level.dimension();
        if (!simulation.mode.precipitation()) return;
        var snapshot = simulation.snapshot();
        if (snapshot.isEmpty()) return;
        Precipitation field = (chunkX, chunkZ) -> {
            var cell = snapshot.get(WeatherSweep.key(chunkX, chunkZ));
            return cell == null ? 0f : cell.precipitation();
        };
        long gameTick = level.getGameTime();
        long seed = level.getSeed() ^ dimension.location().hashCode();
        int frequency = switch (simulation.mode) {
            case GLACIO -> 4;
            case TWILIGHT -> 2;
            default -> 1;
        };
        var views = players.stream().map(player -> new View(player, radius)).toList();
        select(views, dimension.location(), seed, gameTick, frequency, field, flash -> {
            MinecraftForge.EVENT_BUS.post(new StormFlash.Started(level, flash));
            int cellX = flash.cellX();
            int cellZ = flash.cellZ();
            for (var listener : views) {
                if (listener.sees(cellX, cellZ)) StormFlashNetwork.send(listener.player(), flash);
            }
        });
    }

    void select(List<View> views, ResourceLocation dimension, long seed, long gameTick, int frequency,
                Precipitation field, Consumer<StormFlash> emit) {
        visited.clear();
        for (var view : views) {
            for (int cellZ = view.minZ(); cellZ <= view.maxZ(); cellZ++) {
                for (int cellX = view.minX(); cellX <= view.maxX(); cellX++) {
                    if (!visited.add(WeatherSweep.key(cellX, cellZ))) continue;
                    var flash = candidate(dimension, seed, gameTick, frequency, cellX, cellZ, field);
                    if (flash != null) emit.accept(flash);
                }
            }
        }
    }

    static StormFlash candidate(ResourceLocation dimension, long seed, long tick, int frequency,
                                int cellX, int cellZ, Precipitation field) {
        long cellSeed = mix(seed ^ WeatherSweep.key(cellX, cellZ));
        float profile = unit(cellSeed);
        int period = Math.round((20f + 14f * profile) * 20f / (1.26f * frequency));
        long clock = tick + (int) (profile * period);
        if (Math.floorMod(clock, period) != 0) return null;

        long event = mix(cellSeed ^ (Math.floorDiv(clock, period) * 0x9e3779b97f4a7c15L));
        float offsetX = unit(event);
        if (offsetX < 0.37f) return null;
        float onset = Math.max(0.5f, unit(mix(event)));
        int blockX = cellX * CELL_BLOCKS + Math.round((0.36f + 0.28f * offsetX) * CELL_BLOCKS);
        int blockZ = cellZ * CELL_BLOCKS + Math.round((0.36f + 0.28f * unit(mix(event + 1))) * CELL_BLOCKS);
        float chance = precipitationAt(blockX, blockZ, field);
        chance *= chance;
        if (chance <= onset) return null;
        float fade = Math.min(1f, (chance - onset) / Math.min(0.08f, 1f - onset));
        return new StormFlash(dimension, tick, blockX, blockZ, fade * fade * (3f - 2f * fade));
    }

    static float precipitationAt(int blockX, int blockZ, Precipitation field) {
        int chunkX = (blockX - 8) >> 4;
        int chunkZ = (blockZ - 8) >> 4;
        float offsetX = ((blockX - 8) & 15) / 16f;
        float offsetZ = ((blockZ - 8) & 15) / 16f;
        float north = Mth.lerp(offsetX, field.at(chunkX, chunkZ), field.at(chunkX + 1, chunkZ));
        float south = Mth.lerp(offsetX, field.at(chunkX, chunkZ + 1), field.at(chunkX + 1, chunkZ + 1));
        return Mth.lerp(offsetZ, north, south);
    }

    private static float unit(long hash) {
        return (hash >>> 40) * 0x1.0p-24f;
    }

    private static long mix(long value) {
        value = (value ^ value >>> 30) * 0xbf58476d1ce4e5b9L;
        value = (value ^ value >>> 27) * 0x94d049bb133111ebL;
        return value ^ value >>> 31;
    }
}
