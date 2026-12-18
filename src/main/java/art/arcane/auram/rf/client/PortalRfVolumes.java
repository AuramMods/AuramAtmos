package art.arcane.auram.rf.client;

import art.arcane.auram.field.PortalFieldNetwork.Region;
import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.VoxelGrid.Bounds;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.field.client.VoxelTextureUpload;
import art.arcane.auram.rf.RfFlow;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;

import static art.arcane.auram.field.VoxelGrid.BLOCKS;
import static org.lwjgl.opengl.GL12C.*;
import static org.lwjgl.opengl.GL30C.GL_RGBA32UI;
import static org.lwjgl.opengl.GL30C.GL_RGBA_INTEGER;

/** Pooled RF grids for visible entrances. Optics owns one instance for its Bliss pipeline. */
public final class PortalRfVolumes implements AutoCloseable {
    private static final int SIDE = BLOCKS.side();
    private static final int SLOTS = 8;
    private static final int IDLE_FRAMES = 120;

    private final View[] atlas = new View[SLOTS];
    private IntBuffer staging;
    private IntBuffer clocks;
    private int texture;

    /**
     * Returns the block-space origin and atlas layer, followed by the minimum and maximum voxel corners.
     * Null indicates that this destination currently has no rendered RF data.
     */
    public int[] visible(ResourceLocation dimension, BlockPos exit, int frame) {
        var region = Region.at(dimension, exit);
        var sources = PortalRfSources.samples(region);
        View view = null;
        int available = -1;
        for (int index = 0; index < atlas.length; index++) {
            var candidate = atlas[index];
            if (candidate != null && candidate.region.equals(region)) {
                view = candidate;
                break;
            }
            if (candidate == null || frame - candidate.lastFrame >= IDLE_FRAMES) available = index;
        }
        if (view != null && view.lastFrame == frame) return view.descriptor;
        if (view == null) {
            if (sources.isEmpty() || available < 0) return null;
            view = new View(region, available);
            atlas[available] = view;
        }
        view.lastFrame = frame;
        return update(view, sources);
    }

    private int[] update(View view, List<RfFlow.Sample> sources) {
        boolean changed = view.presentation.step(sources, System.nanoTime());
        var tracks = view.presentation.tracks();
        if (tracks.isEmpty()) {
            view.descriptor = null;
            return null;
        }
        boolean upload = changed || view.descriptor == null;
        if (upload) {
            view.bounds = RfVolumePacking.bounds(view.base, tracks);
            view.descriptor = view.bounds.empty() ? null : view.describe();
        }
        if (view.descriptor == null) return null;
        if (texture == 0) allocate();
        VoxelTextureUpload.withUnpackState(texture, () -> {
            if (upload) {
                var bounds = view.bounds;
                RfVolumePacking.pack(view.base, bounds, tracks, staging);
                glTexSubImage3D(GL_TEXTURE_3D, 0, bounds.minX(), bounds.minY(), view.layer + bounds.minZ(),
                        bounds.maxX() - bounds.minX(), bounds.maxY() - bounds.minY(), bounds.maxZ() - bounds.minZ(),
                        GL_RGBA_INTEGER, GL_UNSIGNED_INT, staging);
            }
            int rows = RfVolumePacking.clocks(view.presentation, clocks);
            glTexSubImage3D(GL_TEXTURE_3D, 0, 0, 0, view.layer + SIDE, SIDE, rows, 1,
                    GL_RGBA_INTEGER, GL_UNSIGNED_INT, clocks);
        });
        return view.descriptor;
    }

    private void allocate() {
        texture = glGenTextures();
        staging = BufferUtils.createIntBuffer(BLOCKS.cells() * 4);
        clocks = BufferUtils.createIntBuffer(SIDE * SIDE * 4);
        VoxelTextureUpload.withUnpackState(texture, () -> {
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
            glTexImage3D(GL_TEXTURE_3D, 0, GL_RGBA32UI, SIDE, SIDE, (SIDE + 1) * SLOTS, 0,
                    GL_RGBA_INTEGER, GL_UNSIGNED_INT, (ByteBuffer) null);
        });
    }

    public int texture() {
        return texture;
    }

    @Override
    public void close() {
        glDeleteTextures(texture);
        texture = 0;
        staging = null;
        clocks = null;
        Arrays.fill(atlas, null);
    }

    private static final class View {
        private final Region region;
        private final Position base;
        private final int layer;
        private final RfPresentation presentation = new RfPresentation();
        private int lastFrame;
        private Bounds bounds = Bounds.EMPTY;
        private int[] descriptor;

        private View(Region region, int slot) {
            this.region = region;
            var center = SectionPos.of(region.section()).center();
            this.base = VoxelGrid.originAround(center.getX(), center.getY(), center.getZ());
            this.layer = slot * (SIDE + 1);
        }

        private int[] describe() {
            return new int[] {base.x(), base.y(), base.z(), layer,
                    bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ()};
        }
    }
}
