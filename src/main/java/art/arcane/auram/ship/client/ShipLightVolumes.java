package art.arcane.auram.ship.client;

import art.arcane.auram.field.client.VoxelTextureUpload;
import art.arcane.auram.atmos.mixin.vapor.IrisShaderPackSources;
import art.arcane.auram.ship.ShipFrame;
import com.mojang.logging.LogUtils;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.BitSet;
import java.util.UUID;

import static org.lwjgl.opengl.GL43C.*;

/**
 * Bliss colored light propagated in each nearby ship's own block grid. A volume stays aligned with its ship,
 * so its light only needs propagation after the ship's blocks change.
 */
final class ShipLightVolumes implements AutoCloseable {
    static final int SIDE = 64;
    static final int SLOTS = 4;
    private static final int SECTIONS = SIDE / 16;
    private static final int MARGIN = 8;
    private static final int PALETTE_SIZE = 2048;
    private static final int SOLID = 1; // BLOCK_LPV_SOLID in Bliss's block palette.
    private static final int PROPAGATION_STEPS = 32;
    private static final int IDLE_FRAMES = 60;
    private static final String PALETTE_SOURCE = "/dimensions/compat/optics_lpv_palette.csh";
    private static final String TRANSPORT_SOURCE = "/dimensions/compat/auram_ship_lpv_transport.csh";

    private final Region[] regions = new Region[SLOTS];
    private Object pipeline;
    private int palette;
    private int materials;
    private int light;
    private int nextLight;
    private int transport;
    private int layerUniform;
    private boolean unavailable;
    private ShortBuffer cells;

    /** Returns this frame's region for the ship, or null when no slot or no colored light is available. */
    Region request(ShipFrame ship, double cameraX, double cameraY, double cameraZ, int frame) {
        if (!ready()) return null;
        var plot = ship.toPlot(cameraX, cameraY, cameraZ, new org.joml.Vector3d());
        int ox = axisOrigin(ship.minX(), ship.maxX(), plot.x);
        int oy = axisOrigin(ship.minY(), ship.maxY(), plot.y);
        int oz = axisOrigin(ship.minZ(), ship.maxZ(), plot.z);
        int available = -1;
        for (int slot = 0; slot < regions.length; slot++) {
            var region = regions[slot];
            if (region != null && region.ship.equals(ship.id())) {
                region.lastVisible = frame;
                region.move(ox, oy, oz);
                return region;
            }
            if (region == null || frame - region.lastVisible > IDLE_FRAMES) available = slot;
        }
        if (available < 0) return null;
        var region = new Region(ship.id(), available, ox, oy, oz, frame);
        regions[available] = region;
        return region;
    }

    /** Uploads changed blocks and propagates every region requested this frame. */
    void update(ClientLevel level, int frame) {
        if (unavailable || transport == 0) return;
        try {
            for (var region : regions) {
                if (region == null || region.lastVisible != frame) continue;
                updateRegion(level, region);
            }
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Could not propagate ship colored light", failure);
            close();
            pipeline = Iris.getPipelineManager().getPipelineNullable();
            unavailable = true;
        }
    }

    void blockChanged(BlockPos pos) {
        for (var region : regions) {
            if (region != null) region.blockChanged(pos);
        }
    }

    int texture() {
        return light;
    }

    private boolean ready() {
        Object current = Iris.getPipelineManager().getPipelineNullable();
        if (current != pipeline) {
            // A shader reload can change the pack's light options and palette.
            close();
            unavailable = false;
            pipeline = current;
        }
        if (unavailable) return false;
        if (transport != 0) return true;
        try {
            if (!initialize()) {
                unavailable = true;
                return false;
            }
            return true;
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("Could not prepare ship colored light", failure);
            close();
            pipeline = Iris.getPipelineManager().getPipelineNullable();
            unavailable = true;
            return false;
        }
    }

    private boolean initialize() {
        var pack = Iris.getCurrentPack().orElse(null);
        if (pack == null || !pack.getShaderPackOptions().getOptionValues().getBooleanValueOrDefault("LPV_ENABLED")
                || GL.getCapabilities().glDispatchCompute == 0) return false;
        var sources = ((IrisShaderPackSources) (Object) pack).auram$sourceProvider();
        String paletteSource = sources.apply(AbsolutePackPath.fromAbsolutePath(PALETTE_SOURCE));
        String transportSource = sources.apply(AbsolutePackPath.fromAbsolutePath(TRANSPORT_SOURCE));
        if (paletteSource == null || transportSource == null) {
            LogUtils.getLogger().info("The shader pack has no ship colored light program");
            return false;
        }
        var saved = new ComputeState();
        try {
            glActiveTexture(GL_TEXTURE0);
            transport = program(transportSource);
            glUseProgram(transport);
            glUniform1i(glGetUniformLocation(transport, "previous_light"), 0);
            glUniform1i(glGetUniformLocation(transport, "voxel_sampler"), 1);
            glUniform1i(glGetUniformLocation(transport, "light_data_sampler"), 2);
            layerUniform = glGetUniformLocation(transport, "opticsLayer");
            materials = volume(GL_R16UI, GL_NEAREST);
            light = volume(GL_RGBA8, GL_LINEAR);
            nextLight = volume(GL_RGBA8, GL_NEAREST);
            palette = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, palette);
            glTexStorage2D(GL_TEXTURE_2D, 1, GL_RG32UI, PALETTE_SIZE, 1);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            int paletteProgram = program(paletteSource);
            try {
                glUseProgram(paletteProgram);
                glBindImageTexture(0, palette, 0, false, 0, GL_WRITE_ONLY, GL_RG32UI);
                glDispatchCompute(PALETTE_SIZE / 64, 1, 1);
                glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT);
            } finally {
                glDeleteProgram(paletteProgram);
            }
        } finally {
            saved.restore();
        }
        return true;
    }

    private static int volume(int format, int filter) {
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_3D, texture);
        glTexStorage3D(GL_TEXTURE_3D, 1, format, SIDE, SIDE, SIDE * SLOTS);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, filter);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, filter);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
        return texture;
    }

    static int axisOrigin(int min, int max, double camera) {
        int size = max - min + 1;
        double focus = size + 2 * MARGIN <= SIDE ? (min + max + 1) * 0.5 : Math.max(min, Math.min(max + 1, camera));
        // Section alignment lets one block update invalidate one 16^3 upload.
        return Math.floorDiv((int) Math.floor(focus) - SIDE / 2 + 8, 16) * 16;
    }

    private void updateRegion(ClientLevel level, Region region) {
        int layer = region.slot * SIDE;
        if (region.refreshColumns(level)) {
            // A finite solve must start from dark after an emitter is removed or changes color.
            clearLight(layer);
            uploadDirty(level, region, layer);
        }
        if (region.remaining <= 0) return;
        var saved = new ComputeState();
        try {
            glUseProgram(transport);
            glUniform1i(layerUniform, layer);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_3D, materials);
            glActiveTexture(GL_TEXTURE2);
            glBindTexture(GL_TEXTURE_2D, palette);
            glBindSampler(0, 0);
            glBindSampler(1, 0);
            glBindSampler(2, 0);
            glActiveTexture(GL_TEXTURE0);
            propagate(light, nextLight);
            propagate(nextLight, light);
            region.remaining -= 2;
        } finally {
            saved.restore();
        }
    }

    private void clearLight(int layer) {
        int bytes = SIDE * SIDE * SIDE * 4;
        ByteBuffer zeros = MemoryUtil.memCalloc(bytes);
        try {
            for (int texture : new int[] {light, nextLight}) {
                VoxelTextureUpload.withUnpackState(texture, () -> glTexSubImage3D(GL_TEXTURE_3D, 0, 0, 0, layer,
                        SIDE, SIDE, SIDE, GL_RGBA, GL_UNSIGNED_BYTE, zeros));
            }
        } finally {
            MemoryUtil.memFree(zeros);
        }
    }

    private static void propagate(int input, int output) {
        glBindTexture(GL_TEXTURE_3D, input);
        glBindImageTexture(0, output, 0, true, 0, GL_WRITE_ONLY, GL_RGBA8);
        glDispatchCompute(SIDE / 8, SIDE / 8, SIDE / 4);
        glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
    }

    private void uploadDirty(ClientLevel level, Region region, int layer) {
        if (cells == null) cells = MemoryUtil.memAllocShort(16 * 16 * 16);
        var ids = WorldRenderingSettings.INSTANCE.getBlockStateIds();
        for (int index = region.dirty.nextSetBit(0); index >= 0; index = region.dirty.nextSetBit(index + 1)) {
            int sx = index % SECTIONS, sy = index / SECTIONS % SECTIONS, sz = index / (SECTIONS * SECTIONS);
            int baseX = region.originX + sx * 16, baseY = region.originY + sy * 16, baseZ = region.originZ + sz * 16;
            cells.clear();
            var chunk = region.columns[sx + SECTIONS * sz];
            int sectionIndex = level.getSectionIndexFromSectionY(SectionPos.blockToSectionCoord(baseY));
            var section = chunk == null || sectionIndex < 0 || sectionIndex >= level.getSectionsCount()
                    ? null : chunk.getSection(sectionIndex);
            boolean emitter = false;
            if (section == null || section.hasOnlyAir()) {
                MemoryUtil.memSet(MemoryUtil.memAddress(cells), 0, (long) cells.remaining() * Short.BYTES);
                cells.position(cells.limit());
            } else {
                for (int z = 0; z < 16; z++) {
                    for (int y = 0; y < 16; y++) {
                        for (int x = 0; x < 16; x++) {
                            var state = section.getBlockState(x, y, z);
                            int material = 0;
                            if (!state.isAir()) {
                                material = ids == null ? SOLID : ids.getOrDefault(state, SOLID);
                                if (material < 0 || material >= PALETTE_SIZE) material = SOLID;
                                emitter |= state.getLightEmission() > 0;
                            }
                            cells.put((short) material);
                        }
                    }
                }
            }
            cells.flip();
            region.emitters.set(index, emitter);
            VoxelTextureUpload.withUnpackState(materials, () -> glTexSubImage3D(GL_TEXTURE_3D, 0,
                    baseX - region.originX, baseY - region.originY, layer + baseZ - region.originZ, 16, 16, 16,
                    GL_RED_INTEGER, GL_UNSIGNED_SHORT, cells));
        }
        region.dirty.clear();
        region.remaining = PROPAGATION_STEPS;
    }

    private static int program(String source) {
        int shader = glCreateShader(GL_COMPUTE_SHADER);
        int program = glCreateProgram();
        try {
            glShaderSource(shader, "#version 430 core\n" + source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
                throw new IllegalStateException(glGetShaderInfoLog(shader));
            }
            glAttachShader(program, shader);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) {
                throw new IllegalStateException(glGetProgramInfoLog(program));
            }
            return program;
        } catch (RuntimeException failure) {
            glDeleteProgram(program);
            throw failure;
        } finally {
            glDeleteShader(shader);
        }
    }

    @Override
    public void close() {
        pipeline = null;
        if (transport != 0) glDeleteProgram(transport);
        glDeleteTextures(palette);
        glDeleteTextures(materials);
        glDeleteTextures(light);
        glDeleteTextures(nextLight);
        transport = palette = materials = light = nextLight = 0;
        Arrays.fill(regions, null);
        if (cells != null) {
            MemoryUtil.memFree(cells);
            cells = null;
        }
    }

    static final class Region {
        private final UUID ship;
        final int slot;
        int originX;
        int originY;
        int originZ;
        private final LevelChunk[] columns = new LevelChunk[SECTIONS * SECTIONS];
        private final BitSet dirty = new BitSet(SECTIONS * SECTIONS * SECTIONS);
        private final BitSet emitters = new BitSet(SECTIONS * SECTIONS * SECTIONS);
        private int lastVisible;
        private int remaining;
        private boolean loaded;

        private Region(UUID ship, int slot, int x, int y, int z, int frame) {
            this.ship = ship;
            this.slot = slot;
            this.lastVisible = frame;
            move(x, y, z);
        }

        private void move(int x, int y, int z) {
            if (loaded && x == originX && y == originY && z == originZ) return;
            originX = x;
            originY = y;
            originZ = z;
            Arrays.fill(columns, null);
            dirty.set(0, SECTIONS * SECTIONS * SECTIONS);
            loaded = false;
        }

        /** Detects plot chunks that arrived or were replaced. Returns whether any section needs an upload. */
        private boolean refreshColumns(ClientLevel level) {
            for (int sz = 0; sz < SECTIONS; sz++) {
                for (int sx = 0; sx < SECTIONS; sx++) {
                    var chunk = level.getChunkSource().getChunk(SectionPos.blockToSectionCoord(originX) + sx,
                            SectionPos.blockToSectionCoord(originZ) + sz, ChunkStatus.FULL, false);
                    int column = sx + SECTIONS * sz;
                    if (loaded && chunk == columns[column]) continue;
                    columns[column] = chunk;
                    for (int sy = 0; sy < SECTIONS; sy++) dirty.set(index(sx, sy, sz));
                }
            }
            loaded = true;
            return !dirty.isEmpty();
        }

        private static int index(int sx, int sy, int sz) {
            return sx + SECTIONS * (sy + SECTIONS * sz);
        }

        private void blockChanged(BlockPos pos) {
            int sx = Math.floorDiv(pos.getX() - originX, 16);
            int sy = Math.floorDiv(pos.getY() - originY, 16);
            int sz = Math.floorDiv(pos.getZ() - originZ, 16);
            if (sx < 0 || sy < 0 || sz < 0 || sx >= SECTIONS || sy >= SECTIONS || sz >= SECTIONS) return;
            dirty.set(index(sx, sy, sz));
        }

        boolean lit() {
            return loaded && !emitters.isEmpty();
        }
    }

    /** Restores the bindings a compute dispatch changes on the shared render thread. */
    private static final class ComputeState {
        private final int program = glGetInteger(GL_CURRENT_PROGRAM);
        private final int active = glGetInteger(GL_ACTIVE_TEXTURE);
        private final int image = glGetIntegeri(GL_IMAGE_BINDING_NAME, 0);
        private final int level = glGetIntegeri(GL_IMAGE_BINDING_LEVEL, 0);
        private final boolean layered = glGetIntegeri(GL_IMAGE_BINDING_LAYERED, 0) != 0;
        private final int layer = glGetIntegeri(GL_IMAGE_BINDING_LAYER, 0);
        private final int access = glGetIntegeri(GL_IMAGE_BINDING_ACCESS, 0);
        private final int format = glGetIntegeri(GL_IMAGE_BINDING_FORMAT, 0);
        private final int[] textures3d = new int[3];
        private final int[] textures2d = new int[3];
        private final int[] samplers = new int[3];

        private ComputeState() {
            for (int unit = 0; unit < 3; unit++) {
                glActiveTexture(GL_TEXTURE0 + unit);
                textures3d[unit] = glGetInteger(GL_TEXTURE_BINDING_3D);
                textures2d[unit] = glGetInteger(GL_TEXTURE_BINDING_2D);
                samplers[unit] = glGetInteger(GL_SAMPLER_BINDING);
            }
            glActiveTexture(active);
        }

        private void restore() {
            for (int unit = 0; unit < 3; unit++) {
                glActiveTexture(GL_TEXTURE0 + unit);
                glBindTexture(GL_TEXTURE_3D, textures3d[unit]);
                glBindTexture(GL_TEXTURE_2D, textures2d[unit]);
                glBindSampler(unit, samplers[unit]);
            }
            glBindImageTexture(0, image, level, layered, layer, image == 0 ? GL_READ_ONLY : access,
                    image == 0 ? GL_RGBA8 : format);
            glActiveTexture(active);
            glUseProgram(program);
        }
    }
}
