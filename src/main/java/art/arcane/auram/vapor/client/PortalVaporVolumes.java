package art.arcane.auram.vapor.client;

import art.arcane.auram.field.FieldTicker;
import art.arcane.auram.field.PortalFieldNetwork.Region;
import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.field.VoxelOccupancy;
import art.arcane.auram.field.VoxelOccupancy.SectionOccupancy;
import art.arcane.auram.field.client.VoxelTextureUpload;
import art.arcane.auram.vapor.VaporObstacles;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.BlockGetter;

import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.opengl.GL12C.*;

/** Keeps the existing Vapor solver and packed render output in independent destination regions. */
public final class PortalVaporVolumes implements AutoCloseable {
    private static final VoxelGrid GRID = VoxelGrid.PORTAL_VAPOR;
    private static final int SLOTS = 4;
    private static final int IDLE_FRAMES = 120;
    private final View[] views = new View[SLOTS];
    private int texture;

    public static long[] packSection(BlockGetter terrain, long section) {
        var base = SectionPos.of(section).origin();
        var position = new BlockPos.MutableBlockPos();
        var blocked = new BitSet(VoxelGrid.SECTIONS.cells());
        for (int z = 0; z < 16; z++) {
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    position.set(base.getX() + x, base.getY() + y, base.getZ() + z);
                    if (VaporObstacles.blocksVapor(terrain, position, terrain.getBlockState(position))) {
                        blocked.set(VoxelGrid.SECTIONS.index(x, y, z));
                    }
                }
            }
        }
        return blocked.toLongArray();
    }

    public boolean needsTerrain(ResourceLocation dimension, BlockPos exit) {
        var region = Region.at(dimension, exit);
        if (PortalVaporSources.hasSources(region)) return true;
        for (View view : views) {
            if (view != null && view.region.equals(region) && view.solver.hasVapor()) return true;
        }
        return false;
    }

    /**
     * Returns the integer origin, voxel layer, occupancy bounds and inter-tick blend.
     * The origin is section-aligned and exact in single precision through Minecraft's world border.
     */
    public float[] visible(ResourceLocation dimension, BlockPos exit, int frame, Map<Long, long[]> sections,
                           long dayTime, float rain) {
        if (!VaporCompute.available()) return null;
        var region = Region.at(dimension, exit);
        View view = null;
        int available = -1;
        for (int i = 0; i < views.length; i++) {
            var slot = views[i];
            if (slot != null && slot.region.equals(region)) {
                view = slot;
                break;
            }
            if (slot == null || frame - slot.lastFrame > IDLE_FRAMES) available = i;
        }
        if (view == null) {
            if (!PortalVaporSources.hasSources(region) || available < 0 || sections.isEmpty()) return null;
            if (views[available] != null) views[available].solver.close();
            view = new View(region, available);
            views[available] = view;
        }
        if (view.lastFrame != frame) {
            view.lastFrame = frame;
            view.terrain(sections);
            long now = System.nanoTime();
            if (now >= view.nextTick) {
                view.nextTick = now + (long) FieldTicker.TICK_NANOS;
                if (texture == 0) allocate();
                view.weather.update(dayTime, rain);
                var inputs = new VaporCompute.Inputs(view.occupancy, view.open, null, view.weather.erosion(),
                        view.weather.wind(), PortalVaporSources.takePulses(region), PortalVaporSources.emitters(region),
                        List.of(), List.of());
                view.solver.step(inputs, texture, view.layer);
            }
        }
        if (!view.solver.hasVapor()) return null;
        return view.describe();
    }

    public void retire(int frame) {
        for (int index = 0; index < views.length; index++) {
            var view = views[index];
            if (view != null && frame - view.lastFrame > IDLE_FRAMES) {
                view.solver.close();
                views[index] = null;
            }
        }
    }

    public int texture() {
        return texture;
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
        for (int index = 0; index < views.length; index++) {
            if (views[index] != null) views[index].solver.close();
            views[index] = null;
        }
        glDeleteTextures(texture);
        texture = 0;
    }

    private static final class View {
        private final Region region;
        private final VaporCompute solver = new VaporCompute(GRID);
        private final PortalVaporWeather weather;
        private final Position base;
        private final int layer;
        private Map<Long, long[]> sections;
        private VoxelOccupancy occupancy;
        private BitSet open;
        private long nextTick;
        private int lastFrame = Integer.MIN_VALUE;

        private View(Region region, int slot) {
            this.region = region;
            this.base = region.vaporOrigin();
            this.weather = new PortalVaporWeather(region);
            this.layer = slot * GRID.side();
        }

        private void terrain(Map<Long, long[]> nextSections) {
            if (nextSections == sections) return;
            sections = nextSections;
            var occupied = new HashMap<Position, SectionOccupancy>();
            sections.forEach((key, bits) -> {
                var section = SectionPos.of(key);
                occupied.put(new Position(section.x(), section.y(), section.z()), new SectionOccupancy(BitSet.valueOf(bits)));
            });
            occupancy = new VoxelOccupancy(base, occupied);
            open = occupancy.openBlocks(GRID, base);
        }

        private float[] describe() {
            var bounds = solver.bounds();
            float blend = (float) Math.max(0.0, Math.min(1.0, (System.nanoTime() - solver.publishedAt()) / FieldTicker.TICK_NANOS));
            return new float[] {base.x(), base.y(), base.z(),
                    layer, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ(), blend};
        }
    }
}
