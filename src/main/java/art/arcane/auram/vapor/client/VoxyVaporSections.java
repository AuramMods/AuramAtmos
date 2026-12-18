package art.arcane.auram.vapor.client;

import art.arcane.auram.field.ClientFieldSources.Key;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.field.VoxelOccupancy.SectionOccupancy;
import art.arcane.auram.vapor.VaporDemonstrators;
import art.arcane.auram.vapor.VaporNetwork;
import art.arcane.auram.vapor.VaporObstacles;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.HashMap;
import java.util.function.Predicate;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static art.arcane.auram.field.VoxelGrid.SECTION;
import static art.arcane.auram.field.VoxelGrid.SECTIONS;

/** Reads only block-resolution Voxy snapshots. The terrain cache does no I/O on the client thread. */
final class VoxyVaporSections {
    private static final Access ACCESS = Access.open();
    // The client schedules one read batch at a time for each LOD world.
    private final AtomicReference<long[]> spare = new AtomicReference<>();

    record Tile(SectionOccupancy occupancy, Map<Key, VaporNetwork.Emitter> emitters) {}

    static Object world() {
        if (ACCESS == null) return null;
        try {
            Object renderer = ACCESS.renderer.invoke(null);
            return renderer == null ? null : ACCESS.engine.invoke(renderer);
        } catch (ReflectiveOperationException | LinkageError error) {
            return null;
        }
    }

    CompletableFuture<Map<Position, Tile>> read(Object world, Map<Position, Integer> masks, Predicate<Position> current) {
        return CompletableFuture.supplyAsync(() -> {
            var result = new HashMap<Position, Tile>();
            var materials = new Int2ObjectOpenHashMap<Material>();
            var occupied = new BitSet(SECTIONS.cells());
            for (var request : masks.entrySet()) {
                Position parent = request.getKey();
                if (!current.test(parent)) continue;
                try {
                    result.putAll(ACCESS.read(world, parent, request.getValue(), materials, occupied, spare));
                } catch (InvocationTargetException failure) {
                    if (failure.getCause() instanceof IllegalStateException) break;
                    throw new IllegalStateException("Could not read Voxy terrain for vapor", failure.getCause());
                } catch (Throwable failure) {
                    if (failure instanceof Error error) throw error;
                    throw new IllegalStateException("Could not read Voxy terrain for vapor", failure);
                }
            }
            return result;
        }, Util.backgroundExecutor());
    }

    private record Material(BlockState state, boolean dynamic, boolean solid, VaporDemonstrators.BlockEmitter emitter) {}

    private static boolean blocked(BlockState state, BlockPos at) {
        try {
            return VaporObstacles.blocksVapor(EmptyBlockGetter.INSTANCE, at, state);
        } catch (RuntimeException needsLiveWorld) {
            return true;
        }
    }

    private record Access(Method renderer, Method engine, Method acquire, Method release,
                          Method data, Method copyDataTo, Method coverage, Method known,
                          Method mapper, Method state, MethodHandle blockId) {
        static Access open() {
            try {
                Class<?> getter = Class.forName("me.cortex.voxy.client.core.IGetVoxyRenderSystem");
                Method renderer = getter.getMethod("getNullable");
                Method engine = renderer.getReturnType().getMethod("getEngine");
                Class<?> world = engine.getReturnType();
                Method acquire = world.getMethod("acquireIfExists", int.class, int.class, int.class, int.class);
                Class<?> section = acquire.getReturnType();
                Method copyDataTo;
                try {
                    copyDataTo = section.getMethod("copyDataTo", long[].class);
                } catch (NoSuchMethodException olderVersion) {
                    copyDataTo = null;
                }
                Method coverage = section.getMethod("getSurfaceData");
                Method mapper = world.getMethod("getMapper");
                Class<?> map = mapper.getReturnType();
                return new Access(renderer, engine, acquire, section.getMethod("release"),
                        section.getMethod("copyData"), copyDataTo, coverage, coverage.getReturnType().getMethod("isKnownVoxel", int.class),
                        mapper, map.getMethod("getBlockStateFromBlockId", int.class),
                        MethodHandles.publicLookup().unreflect(map.getMethod("getBlockId", long.class)));
            } catch (ClassNotFoundException missing) {
                return null;
            } catch (ReflectiveOperationException | LinkageError error) {
                LogUtils.getLogger().debug("Voxy block-resolution vapor data is unavailable", error);
                return null;
            }
        }

        Map<Position, Tile> read(Object world, Position parent, int mask, Int2ObjectOpenHashMap<Material> materials,
                                 BitSet occupied, AtomicReference<long[]> spare) throws Throwable {
            Object section = acquire.invoke(world, 0, parent.x(), parent.y(), parent.z());
            if (section == null) return Map.of();
            long[] scratch = null;
            try {
                if (copyDataTo != null) {
                    scratch = spare.getAndSet(null);
                    if (scratch == null) scratch = new long[8 * SECTIONS.cells()];
                }
                long[] blocks;
                synchronized (section) {
                    Object coverageData = coverage.invoke(section);
                    for (int child = 0; child < 8; child++) {
                        if ((mask & (1 << child)) == 0) continue;
                        int base = index((child & 1) * SECTION, (child >> 2) * SECTION, ((child >> 1) & 1) * SECTION);
                        if (!(boolean) known.invoke(coverageData, base)) mask &= ~(1 << child);
                    }
                    if (mask == 0) return Map.of();
                    if (scratch == null) {
                        blocks = (long[]) data.invoke(section);
                    } else {
                        copyDataTo.invoke(section, scratch);
                        blocks = scratch;
                    }
                }
                Object mapping = mapper.invoke(world);
                var result = new HashMap<Position, Tile>();
                for (int y = 0; y < 2; y++) {
                    for (int z = 0; z < 2; z++) {
                        for (int x = 0; x < 2; x++) {
                            int base = index(x * SECTION, y * SECTION, z * SECTION);
                            if ((mask & (1 << ((y << 2) | (z << 1) | x))) == 0) continue;
                            Position tile = new Position(parent.x() * 2 + x, parent.y() * 2 + y, parent.z() * 2 + z);
                            result.put(tile, readTile(tile, blocks, base, mapping, materials, occupied));
                        }
                    }
                }
                return result;
            } finally {
                if (scratch != null) spare.compareAndSet(null, scratch);
                release.invoke(section);
            }
        }

        private Tile readTile(Position tile, long[] blocks, int base, Object mapping,
                              Int2ObjectOpenHashMap<Material> materials, BitSet occupied) throws Throwable {
            occupied.clear();
            var emitters = new HashMap<Key, VaporNetwork.Emitter>();
            var cursor = new BlockPos.MutableBlockPos();
            for (int z = 0; z < SECTION; z++) {
                for (int y = 0; y < SECTION; y++) {
                    for (int x = 0; x < SECTION; x++) {
                        int id = (int) blockId.invokeExact(blocks[base + index(x, y, z)]);
                        if (id == 0) continue;
                        Material material = materials.get(id);
                        if (material == null) {
                            BlockState block = (BlockState) state.invoke(mapping, id);
                            boolean dynamic = block.getBlock().hasDynamicShape();
                            material = new Material(block, dynamic, !dynamic && blocked(block, BlockPos.ZERO),
                                    VaporDemonstrators.blockEmitter(block));
                            materials.put(id, material);
                        }
                        if (material.dynamic || material.emitter != null)
                            cursor.set(tile.x() * SECTION + x, tile.y() * SECTION + y, tile.z() * SECTION + z);
                        if (material.solid || (material.dynamic && blocked(material.state, cursor)))
                            occupied.set(SECTIONS.index(x, y, z));
                        var emitter = material.emitter == null ? null : material.emitter.at(cursor);
                        if (emitter != null) emitters.put(new Key(emitter.id(), cursor), emitter);
                    }
                }
            }
            return new Tile(new SectionOccupancy(occupied), Map.copyOf(emitters));
        }

        private static int index(int x, int y, int z) {
            return (y << 10) | (z << 5) | x;
        }
    }
}
