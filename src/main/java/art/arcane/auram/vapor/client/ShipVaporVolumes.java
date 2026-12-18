package art.arcane.auram.vapor.client;

import art.arcane.auram.field.ClientFieldSources;
import art.arcane.auram.field.FieldTicker;
import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.VoxelGrid.Bounds;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.field.VoxelOccupancy;
import art.arcane.auram.field.VoxelOccupancy.SectionOccupancy;
import art.arcane.auram.field.client.VoxelTextureUpload;
import art.arcane.auram.ship.ShipFrame;
import art.arcane.auram.vapor.VaporDemonstrators;
import art.arcane.auram.vapor.VaporNetwork;
import art.arcane.auram.vapor.VaporObstacles;
import com.mojang.logging.LogUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.joml.Vector3d;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static art.arcane.auram.field.VoxelGrid.SECTION;
import static art.arcane.auram.field.VoxelGrid.SECTIONS;
import static org.lwjgl.opengl.GL12C.*;

/**
 * Runs Vapor in each nearby ship's own block grid, so smoke inside a cabin moves and turns with the ship.
 * Density that leaves the hull's bounds is handed to the world field at the block it reached.
 */
public final class ShipVaporVolumes implements AutoCloseable {
    public static final int SIDE = 48;
    public static final int SLOTS = 4;
    static final VoxelGrid GRID = new VoxelGrid(SIDE, 1);
    private static final int MARGIN = 4;
    private static final int FOLLOW_STEP = 4;
    private static final int IDLE_FRAMES = 120;
    private static final int SECTION_READS_PER_TICK = 8;
    private static final int ADMISSION_FRAMES = 40;
    private static final SectionOccupancy OPEN = new SectionOccupancy(new BitSet());
    private final Volume[] volumes = new Volume[SLOTS];
    private final Map<BlockPos, float[]> leaked = new HashMap<>();
    private final Map<UUID, Integer> idleUntil = new HashMap<>();
    private int texture;
    private boolean unavailable;

    /** A ship's vapor this frame: grid origin in plot blocks, atlas layer, occupied cells and inter-tick blend. */
    public record View(Position origin, int layer, Bounds bounds, float blend) {}

    /**
     * Advances the ship's solver at the field tick rate. Returns null when the ship has no vapor to draw.
     * Call {@link #flush(ClientLevel)} after every ship has been visited.
     */
    public View visit(ClientLevel level, ShipFrame ship, double cameraX, double cameraY, double cameraZ, int frame) {
        if (unavailable || !VaporCompute.available()) return null;
        try {
            return advance(level, ship, cameraX, cameraY, cameraZ, frame);
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Could not simulate ship vapor", failure);
            close();
            unavailable = true;
            return null;
        }
    }

    private View advance(ClientLevel level, ShipFrame ship, double cameraX, double cameraY, double cameraZ, int frame) {
        var plot = ship.toPlot(cameraX, cameraY, cameraZ, new Vector3d());
        var origin = new Position(axisOrigin(ship.minX(), ship.maxX(), plot.x), axisOrigin(ship.minY(), ship.maxY(), plot.y),
                axisOrigin(ship.minZ(), ship.maxZ(), plot.z));
        Volume volume = null;
        int available = -1;
        for (int slot = 0; slot < volumes.length; slot++) {
            var candidate = volumes[slot];
            if (candidate != null && candidate.ship.equals(ship.id())) {
                volume = candidate;
                break;
            }
            if (candidate == null) available = slot;
        }
        if (volume == null) {
            if (available < 0 || !admit(level, ship, origin, frame)) return null;
            volume = new Volume(ship.id(), available, this::leak);
            volumes[available] = volume;
        }
        if (volume.lastFrame != frame) {
            volume.lastFrame = frame;
            volume.move(origin, ship);
            long now = System.nanoTime();
            if (!net.minecraft.client.Minecraft.getInstance().isPaused() && now >= volume.nextTick) {
                volume.nextTick = now + FieldTicker.TICK_NANOS;
                if (volume.readTerrain(level) && (!volume.emitters.isEmpty() || volume.solver.hasVapor())) {
                    if (texture == 0) allocate();
                    volume.solver.keep(volume.keep(ship), new Leak(ship, volume.origin));
                    var inputs = new VaporCompute.Inputs(volume.occupancy, volume.open, null, VaporVolume.Erosion.CLEAR,
                            VaporWeatherWind.CALM, List.of(), volume.emitters, List.of(), List.of());
                    volume.solver.step(inputs, texture, volume.layer);
                }
            }
        }
        if (!volume.solver.hasVapor()) return null;
        float blend = (float) Math.max(0.0, Math.min(1.0,
                (System.nanoTime() - volume.solver.publishedAt()) / FieldTicker.TICK_NANOS));
        return new View(volume.solver.origin(), volume.layer, volume.solver.bounds(), blend);
    }

    /** Hands this frame's leaked density to the world field. */
    public void flush(ClientLevel level) {
        if (leaked.isEmpty()) return;
        leaked.forEach((pos, amount) -> VaporClient.deposit(level, pos, amount[0], amount[1]));
        leaked.clear();
    }

    public void retire(int frame) {
        for (int slot = 0; slot < volumes.length; slot++) {
            var volume = volumes[slot];
            if (volume != null && volume.lastFrame != frame && volume.solver.finishDrains()
                    && frame - volume.lastFrame > IDLE_FRAMES) {
                volume.solver.close();
                volumes[slot] = null;
            }
        }
    }

    public void blockChanged(BlockPos pos) {
        for (var volume : volumes) {
            if (volume != null) volume.blockChanged(pos);
        }
    }

    public int texture() {
        return texture;
    }

    private void leak(Object context, int cell, float density, float flux) {
        if (!(context instanceof Leak leak) || density <= 0.0f) return;
        int side = GRID.side();
        int x = leak.origin.x() + cell % side;
        int y = leak.origin.y() + cell / side % side;
        int z = leak.origin.z() + cell / (side * side);
        var world = leak.ship.toWorld(x + 0.5, y + 0.5, z + 0.5, new Vector3d());
        var pos = BlockPos.containing(world.x, world.y, world.z);
        float[] amount = leaked.computeIfAbsent(pos, ignored -> new float[2]);
        amount[0] += density;
        amount[1] += flux;
    }

    /** A ship needs a lit source before it gets a solver slot. Unlit ships are rechecked occasionally. */
    private boolean admit(ClientLevel level, ShipFrame ship, Position origin, int frame) {
        Integer until = idleUntil.get(ship.id());
        if (until != null && frame - until < 0) return false;
        if (hasEmitters(level, ship, origin)) {
            idleUntil.remove(ship.id());
            return true;
        }
        if (idleUntil.size() > 256) idleUntil.clear();
        idleUntil.put(ship.id(), frame + ADMISSION_FRAMES);
        return false;
    }

    private static boolean hasEmitters(ClientLevel level, ShipFrame ship, Position origin) {
        var sources = new ArrayList<VaporNetwork.Emitter>();
        ClientFieldSources.VAPOR.collect(level, origin, GRID, sources);
        for (var source : sources) {
            if (ship.contains(source.position()) || ship.contains(source.position().below())) return true;
        }
        var pos = new BlockPos.MutableBlockPos();
        var first = origin.section();
        var last = GRID.lastSection(origin);
        for (int sx = Math.max(first.x(), ship.minX() >> 4); sx <= Math.min(last.x(), ship.maxX() >> 4); sx++) {
            for (int sz = Math.max(first.z(), ship.minZ() >> 4); sz <= Math.min(last.z(), ship.maxZ() >> 4); sz++) {
                var chunk = level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                for (int sy = Math.max(first.y(), ship.minY() >> 4); sy <= Math.min(last.y(), ship.maxY() >> 4); sy++) {
                    int index = level.getSectionIndexFromSectionY(sy);
                    if (index < 0 || index >= level.getSectionsCount()) continue;
                    var section = chunk.getSection(index);
                    if (section.hasOnlyAir() || !section.maybeHas(ShipVaporVolumes::mayEmit)) continue;
                    for (int z = 0; z < SECTION; z++) {
                        for (int y = 0; y < SECTION; y++) {
                            for (int x = 0; x < SECTION; x++) {
                                var state = section.getBlockState(x, y, z);
                                if (!mayEmit(state)) continue;
                                pos.set((sx << 4) + x, (sy << 4) + y, (sz << 4) + z);
                                boolean[] found = {false};
                                VaporDemonstrators.clientEmitter(level, pos, state, ignored -> found[0] = true);
                                if (found[0]) return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private static boolean mayEmit(net.minecraft.world.level.block.state.BlockState state) {
        return !state.isAir() && (state.getLightEmission() > 0 || state.is(net.minecraft.world.level.block.Blocks.LAVA_CAULDRON)
                || state.getBlock().builtInRegistryHolder().key().location().getNamespace().equals("thaumaturge"));
    }

    static int axisOrigin(int min, int max, double camera) {
        int side = GRID.side();
        int size = max - min + 1;
        if (size + 2 * MARGIN <= side) return Math.floorDiv(min + max + 1, 2) - side / 2;
        // Larger hulls keep the part around the camera. Steps keep the solver from shifting every frame.
        double focus = Math.max(min, Math.min(max + 1, camera));
        return Math.floorDiv((int) Math.floor(focus) - side / 2, FOLLOW_STEP) * FOLLOW_STEP;
    }

    private void allocate() {
        texture = glGenTextures();
        VoxelTextureUpload.withUnpackState(texture, () -> {
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
            glTexImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, GRID.side(), GRID.side(), GRID.side() * SLOTS, 0,
                    GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
        });
    }

    @Override
    public void close() {
        unavailable = false;
        for (int slot = 0; slot < volumes.length; slot++) {
            if (volumes[slot] != null) volumes[slot].solver.close();
            volumes[slot] = null;
        }
        leaked.clear();
        idleUntil.clear();
        glDeleteTextures(texture);
        texture = 0;
    }

    private record Leak(ShipFrame ship, Position origin) {}

    private static final class Volume {
        private final UUID ship;
        private final int layer;
        private final VaporCompute solver;
        private final Map<Position, SectionOccupancy> sections = new HashMap<>();
        private final Map<Position, List<VaporNetwork.Emitter>> sectionEmitters = new HashMap<>();
        private final Set<Position> dirty = new LinkedHashSet<>();
        private final Map<Long, Object> columns = new HashMap<>();
        private Position origin;
        private int minX, minY, minZ, maxX, maxY, maxZ;
        private VoxelOccupancy occupancy;
        private BitSet open;
        private List<VaporVolume.Source> emitters = List.of();
        private boolean changed = true;
        private long nextTick;
        private int lastFrame = Integer.MIN_VALUE;

        private Volume(UUID ship, int slot, VaporCompute.DrainSink drain) {
            this.ship = ship;
            this.layer = slot * GRID.side();
            this.solver = new VaporCompute(GRID, drain);
        }

        private void move(Position next, ShipFrame frame) {
            boolean hullChanged = frame.minX() != minX || frame.minY() != minY || frame.minZ() != minZ
                    || frame.maxX() != maxX || frame.maxY() != maxY || frame.maxZ() != maxZ;
            if (next.equals(origin) && !hullChanged) return;
            origin = next;
            minX = frame.minX();
            minY = frame.minY();
            minZ = frame.minZ();
            maxX = frame.maxX();
            maxY = frame.maxY();
            maxZ = frame.maxZ();
            var first = origin.section();
            var last = GRID.lastSection(origin);
            sections.keySet().removeIf(section -> !between(section, first, last));
            sectionEmitters.keySet().removeIf(section -> !between(section, first, last));
            for (int x = first.x(); x <= last.x(); x++) {
                for (int y = first.y(); y <= last.y(); y++) {
                    for (int z = first.z(); z <= last.z(); z++) {
                        var section = new Position(x, y, z);
                        if (!sections.containsKey(section)) dirty.add(section);
                    }
                }
            }
            changed = true;
        }

        private static boolean between(Position section, Position first, Position last) {
            return section.x() >= first.x() && section.x() <= last.x() && section.y() >= first.y()
                    && section.y() <= last.y() && section.z() >= first.z() && section.z() <= last.z();
        }

        private void blockChanged(BlockPos pos) {
            if (origin == null) return;
            var section = new Position(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
            if (sections.containsKey(section)) dirty.add(section);
        }

        /** Reads changed plot sections. Returns whether every section in the grid is known. */
        private boolean readTerrain(ClientLevel level) {
            var first = origin.section();
            var last = GRID.lastSection(origin);
            for (int x = first.x(); x <= last.x(); x++) {
                for (int z = first.z(); z <= last.z(); z++) {
                    var chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                    long key = net.minecraft.world.level.ChunkPos.asLong(x, z);
                    if (columns.get(key) == chunk && columns.containsKey(key)) continue;
                    columns.put(key, chunk);
                    for (int y = first.y(); y <= last.y(); y++) dirty.add(new Position(x, y, z));
                }
            }
            int reads = 0;
            var pending = dirty.iterator();
            while (pending.hasNext() && reads < SECTION_READS_PER_TICK) {
                var section = pending.next();
                pending.remove();
                if (!between(section, first, last)) continue;
                reads += readSection(level, section) ? 1 : 0;
                changed = true;
            }
            if (!dirty.isEmpty()) return false;
            if (changed) {
                occupancy = new VoxelOccupancy(origin, sections);
                open = occupancy.openBlocks(GRID, origin);
                changed = false;
            }
            // Tracked client sources, such as machines, can start without a block change.
            var merged = new LinkedHashSet<VaporNetwork.Emitter>();
            sectionEmitters.values().forEach(merged::addAll);
            var tracked = new ArrayList<VaporNetwork.Emitter>();
            ClientFieldSources.VAPOR.collect(level, origin, GRID, tracked);
            merged.addAll(tracked);
            var sources = new ArrayList<VaporVolume.Source>(merged.size());
            for (var emitter : merged) {
                var vent = emitter.position();
                if (vent.getX() < minX || vent.getX() > maxX || vent.getZ() < minZ || vent.getZ() > maxZ
                        || vent.getY() < minY || vent.getY() > maxY + 1) continue;
                if (GRID.contains(vent.getX() - origin.x(), vent.getY() - origin.y(), vent.getZ() - origin.z())) {
                    sources.add(VaporClient.vaporSource(emitter));
                }
            }
            emitters = sources;
            return true;
        }

        /** Returns whether blocks were read. Sections beyond the hull's bounds are open air without a read. */
        private boolean readSection(ClientLevel level, Position section) {
            int bx = section.x() << 4, by = section.y() << 4, bz = section.z() << 4;
            sectionEmitters.remove(section);
            if (bx > maxX || by > maxY || bz > maxZ || bx + SECTION <= minX || by + SECTION <= minY || bz + SECTION <= minZ) {
                sections.put(section, OPEN);
                return false;
            }
            var chunk = level.getChunkSource().getChunk(section.x(), section.z(), ChunkStatus.FULL, false);
            int index = level.getSectionIndexFromSectionY(section.y());
            if (chunk == null || index < 0 || index >= level.getSectionsCount() || chunk.getSection(index).hasOnlyAir()) {
                sections.put(section, OPEN);
                return false;
            }
            var blocks = chunk.getSection(index);
            var occupied = new BitSet(SECTIONS.cells());
            var found = new ArrayList<VaporNetwork.Emitter>();
            var pos = new BlockPos.MutableBlockPos();
            for (int z = 0; z < SECTION; z++) {
                for (int y = 0; y < SECTION; y++) {
                    for (int x = 0; x < SECTION; x++) {
                        var state = blocks.getBlockState(x, y, z);
                        if (state.isAir()) continue;
                        pos.set(bx + x, by + y, bz + z);
                        // The solver has one occupancy bit per block. Closed cabin doors and hatches seal that cell.
                        boolean shut = (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof TrapDoorBlock)
                                && !state.getValue(BlockStateProperties.OPEN);
                        if (shut || VaporObstacles.blocksVapor(level, pos, state)) occupied.set(SECTIONS.index(x, y, z));
                        if (mayEmit(state)) VaporDemonstrators.clientEmitter(level, pos.immutable(), state, found::add);
                    }
                }
            }
            sections.put(section, new SectionOccupancy(occupied));
            if (!found.isEmpty()) sectionEmitters.put(section, found);
            return true;
        }

        /** The hull's bounds in grid cells. Density outside them belongs to the world. */
        private Bounds keep(ShipFrame frame) {
            int side = GRID.side();
            int lowX = Math.max(0, frame.minX() - origin.x()), highX = Math.min(side, frame.maxX() + 1 - origin.x());
            int lowY = Math.max(0, frame.minY() - origin.y()), highY = Math.min(side, frame.maxY() + 1 - origin.y());
            int lowZ = Math.max(0, frame.minZ() - origin.z()), highZ = Math.min(side, frame.maxZ() + 1 - origin.z());
            if (lowX >= highX || lowY >= highY || lowZ >= highZ) return Bounds.EMPTY;
            return new Bounds(lowX, lowY, lowZ, highX, highY, highZ);
        }
    }
}
