package art.arcane.auram.weather.client;

import art.arcane.auram.atmos.client.AtmosClient;
import com.mojang.blaze3d.platform.GlStateManager;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderingPhase;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.api.v0.IrisApi;
import net.irisshaders.iris.gl.uniform.UniformHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.level.levelgen.Heightmap;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryUtil;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;

import static art.arcane.auram.weather.client.WeatherClient.CELL_STRIDE;
import static art.arcane.auram.weather.client.WeatherClient.PRESSURE;
import static art.arcane.auram.weather.client.WeatherClient.RAIN;
import static art.arcane.auram.weather.client.WeatherClient.SNOW;
import static art.arcane.auram.weather.client.WeatherClient.TEXTURE_CHANNELS;
import static net.irisshaders.iris.gl.uniform.UniformUpdateFrequency.PER_FRAME;
import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL12C.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL15C.glBindBuffer;
import static org.lwjgl.opengl.GL21C.GL_PIXEL_UNPACK_BUFFER;
import static org.lwjgl.opengl.GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING;
import static org.lwjgl.opengl.GL30C.GL_RGBA32F;
import static org.lwjgl.opengl.GL20C.glGetUniformLocation;

public final class WeatherTexture {
    public static final String SAMPLER = "auramWeather";
    public static final String FLUX_SAMPLER = "auramFlux";
    private static final int TILE = WeatherClient.TILE;
    private static final int ROOF_SIDE = 128;
    private static final int[] UNPACK_PARAMETERS = {
            GL_UNPACK_ALIGNMENT, GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_PIXELS, GL_UNPACK_SKIP_ROWS
    };
    private static final int[] PRIOR_UNPACK = new int[UNPACK_PARAMETERS.length];
    private static final FloatBuffer ROOF_BUFFER = BufferUtils.createFloatBuffer(ROOF_SIDE * ROOF_SIDE);
    private static final FloatBuffer CLOCK_BUFFER = BufferUtils.createFloatBuffer(4);
    private static final FloatBuffer TILE_BUFFER = BufferUtils.createFloatBuffer(TILE * TILE * 4);
    private static final FloatBuffer EMPTY_TILE = BufferUtils.createFloatBuffer(TILE * TILE * 4);
    private static final Long2ObjectOpenHashMap<WeatherClient.Frame> UPLOADED = new Long2ObjectOpenHashMap<>();
    private static final int FLUX_CHANNELS = 4;
    private static final ByteBuffer FLUX_TILE_BUFFER = BufferUtils.createByteBuffer(TILE * TILE * FLUX_CHANNELS);
    private static final LongOpenHashSet FLUX_TILES = new LongOpenHashSet();
    private static final LongOpenHashSet RADIATION_TILES = new LongOpenHashSet();
    private static final LongOpenHashSet PRECIPITATING_TILES = new LongOpenHashSet();
    private static final Vector3f GRID = new Vector3f();
    private static final Vector3f ROOF = new Vector3f();
    private static float nextRoofRefresh;
    private static final Vector4f BOUNDS = new Vector4f();
    private static int texture;
    private static int fluxTexture;
    private static int originX;
    private static int originZ;
    private static int side;
    private static long windowId;
    private static int uploadedRevision;
    private static boolean active;
    private static boolean hasField;
    private static float time;
    private static float fluxTime;
    private static boolean auramBliss;
    private static final String DISCARD_VANILLA_WEATHER = "auramDiscardVanillaWeather";
    private static WeakReference<ShaderInstance> checkedWeatherShader = new WeakReference<>(null);
    private static boolean discardsVanillaWeather;

    private WeatherTexture() {}

    public static void uniforms(UniformHolder uniforms) {
        uniforms.uniform1b(PER_FRAME, "auramAstralDimension", WeatherClient::inAstralDimension);
        uniforms.uniform1b(PER_FRAME, "auramGlacioDimension", WeatherClient::inGlacioDimension);
        uniforms.uniform1i(PER_FRAME, "auramRockyPlanet", WeatherClient::rockyPlanetProfile);
        uniforms.uniform1b(PER_FRAME, "auramWeatherActive", () -> active);
        uniforms.uniform1b(PER_FRAME, "auramFluxActive", () -> !FLUX_TILES.isEmpty());
        uniforms.uniform1b(PER_FRAME, "auramRadiationActive", () -> !RADIATION_TILES.isEmpty());
        uniforms.uniform1b(PER_FRAME, "auramFluxLocalField",
                () -> WeatherClient.window != null && WeatherClient.window.localFlux());
        uniforms.uniform1b(PER_FRAME, "auramFluxOverworld", WeatherClient::hasOverworldWeather);
        uniforms.uniform1f(PER_FRAME, "auramFluxTime", () -> fluxTime);
        uniforms.uniform1b(PER_FRAME, "auramWeatherHasField", () -> hasField);
        uniforms.uniform1b(PER_FRAME, DISCARD_VANILLA_WEATHER, () -> hasField);
        uniforms.uniform1b(PER_FRAME, "auramWeatherDry", PRECIPITATING_TILES::isEmpty);
        uniforms.uniform3f(PER_FRAME, "auramWeatherGrid", () -> GRID);
        uniforms.uniform4f(PER_FRAME, "auramWeatherBounds", () -> BOUNDS);
        uniforms.uniform1f(PER_FRAME, "auramWeatherTime", () -> time);
        uniforms.uniform3f(PER_FRAME, "auramWeatherRoof", () -> ROOF);
        StormFlashAtlas.uniforms(uniforms);
    }

    public static int texture() {
        return texture;
    }

    public static int fluxTexture() {
        return fluxTexture;
    }

    public static boolean isAuramBliss() { return auramBliss; }

    public static boolean discardsVanillaWeather() {
        if (!hasField || !auramBliss || !WeatherClient.hasOverworldWeather()) return false;
        var pipeline = Iris.getPipelineManager().getPipelineNullable();
        if (!(pipeline instanceof IrisRenderingPipeline iris) || iris.getPhase() != WorldRenderingPhase.RAIN_SNOW) {
            return false;
        }
        var shader = iris.getShaderMap().getShader(ShaderKey.WEATHER);
        if (shader == null || GameRenderer.getParticleShader() != shader) return false;
        if (shader != checkedWeatherShader.get()) {
            // Only a linked weather program which explicitly discards this draw can opt in.
            discardsVanillaWeather = glGetUniformLocation(shader.getId(), DISCARD_VANILLA_WEATHER) >= 0;
            checkedWeatherShader = new WeakReference<>(shader);
        }
        return discardsVanillaWeather;
    }

    public static boolean marksVanillaRain() {
        return auramBliss && !RADIATION_TILES.isEmpty();
    }

    public static boolean rendersProceduralPrecipitation() {
        return auramBliss && WeatherClient.hasWeather() && IrisApi.getInstance().isShaderPackInUse();
    }

    public static void prepareFrame() {
        long start = AtmosClient.start();
        try {
            prepareFrameMeasured();
        } finally {
            AtmosClient.finish(AtmosClient.Lane.WEATHER, start);
        }
    }

    private static void prepareFrameMeasured() {
        String pack = Iris.getCurrentPackName();
        auramBliss = "AuramBliss".equalsIgnoreCase(pack) || "AuramBliss.zip".equalsIgnoreCase(pack);
        boolean hasDimensionField = WeatherClient.hasField();
        hasField = hasDimensionField && !WeatherClient.window.fluxOnly();
        active = hasField && !WeatherClient.clear;
        if (!hasDimensionField) {
            StormFlashAtlas.reset();
            if (texture != 0) {
                GlStateManager._deleteTexture(texture);
                if (fluxTexture != 0) GlStateManager._deleteTexture(fluxTexture);
                fluxTexture = 0;
                FLUX_TILES.clear();
                RADIATION_TILES.clear();
                texture = 0;
                UPLOADED.clear();
                PRECIPITATING_TILES.clear();
                side = 0;
                ROOF.zero();
            }
            return;
        }

        var window = WeatherClient.window;
        int minX = window.x() - window.radius();
        int minZ = window.z() - window.radius();
        int nextX = Math.floorDiv(minX, TILE) * TILE;
        int nextZ = Math.floorDiv(minZ, TILE) * TILE;
        int nextSide = ((2 * window.radius() + 1 + (TILE - 1) * 2) / TILE) * TILE;
        time = WeatherClient.seconds();
        var client = Minecraft.getInstance();
        // Both cloud pulse wavelengths repeat at 180 seconds. Game time freezes with the world.
        fluxTime = (Math.floorMod(client.level.getGameTime(), 3600) + client.getFrameTime()) / 20f;
        var camera = window.fluxOnly() ? null : client.getCameraEntity();
        int roofX = camera == null ? 0 : (((int) Math.floor(camera.getX()) & ~15) - ROOF_SIDE / 2);
        int roofZ = camera == null ? 0 : (((int) Math.floor(camera.getZ()) & ~15) - ROOF_SIDE / 2);
        boolean needsRoof = camera != null && (ROOF.z == 0 || time >= nextRoofRefresh || ROOF.x != roofX || ROOF.y != roofZ);
        boolean changed = uploadedRevision != WeatherClient.revision;
        boolean allocate = texture == 0 || side != nextSide || originX != nextX || originZ != nextZ
                || windowId != window.id();
        boolean uploadFlashes = StormFlashAtlas.needsUpload(allocate, time);
        GRID.set(nextX, nextZ, nextSide);
        BOUNDS.set(minX, minZ, window.x() + window.radius() + 1, window.z() + window.radius() + 1);
        if (camera == null) {
            ROOF.zero();
        }
        if (!allocate && !changed && !needsRoof && !uploadFlashes) {
            return;
        }

        int bound = glGetInteger(GL_TEXTURE_BINDING_2D);
        int unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        if (texture == 0) {
            texture = GlStateManager._genTexture();
        }
        for (int i = 0; i < UNPACK_PARAMETERS.length; i++) {
            PRIOR_UNPACK[i] = glGetInteger(UNPACK_PARAMETERS[i]);
            glPixelStorei(UNPACK_PARAMETERS[i], i == 0 ? 4 : 0);
        }
        try {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            GlStateManager._bindTexture(texture);
            if (allocate) {
                originX = nextX;
                originZ = nextZ;
                side = nextSide;
                windowId = window.id();
                UPLOADED.clear();
                PRECIPITATING_TILES.clear();
                ROOF.zero();
                allocate();
                if (fluxTexture != 0) {
                    GlStateManager._deleteTexture(fluxTexture);
                    fluxTexture = 0;
                }
                FLUX_TILES.clear();
                RADIATION_TILES.clear();
            }
            if (allocate || changed) {
                if (!allocate) clearExpiredTiles(!window.fluxOnly());
                uploadChangedTiles(!window.fluxOnly());
                uploadedRevision = WeatherClient.revision;
            }
            if (camera != null && (allocate || needsRoof)) {
                updateRoof(roofX, roofZ);
            }
            if (uploadFlashes) StormFlashAtlas.upload(originX, originZ, side, Math.max(ROOF_SIDE, side), clockStart());
        } finally {
            for (int i = 0; i < UNPACK_PARAMETERS.length; i++) {
                glPixelStorei(UNPACK_PARAMETERS[i], PRIOR_UNPACK[i]);
            }
            GlStateManager._bindTexture(bound);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack);
        }
    }

    private static void allocate() {
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        int width = Math.max(ROOF_SIDE, side);
        int height = clockStart() + side / TILE;
        FloatBuffer empty = MemoryUtil.memCallocFloat(width * height * 4);
        try {
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, width, height, 0, GL_RGBA, GL_FLOAT, empty);
        } finally {
            MemoryUtil.memFree(empty);
        }
    }

    private static void updateRoof(int x, int z) {
        var source = Minecraft.getInstance().level.getChunkSource();
        boolean changed = ROOF.z == 0;
        for (int dz = 0; dz < ROOF_SIDE; dz += TILE) {
            for (int dx = 0; dx < ROOF_SIDE; dx += TILE) {
                var column = source.getChunkNow((x + dx) >> 4, (z + dz) >> 4);
                for (int j = 0; j < TILE; j++) {
                    for (int i = 0; i < TILE; i++) {
                        int index = (dz + j) * ROOF_SIDE + dx + i;
                        float ceiling = column == null ? -32768 :
                                column.getHeight(Heightmap.Types.MOTION_BLOCKING, i, j) + 1;
                        if (ceiling != ROOF_BUFFER.get(index)) {
                            ROOF_BUFFER.put(index, ceiling);
                            changed = true;
                        }
                    }
                }
            }
        }
        if (changed) {
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, side * 3, ROOF_SIDE, ROOF_SIDE, GL_RED, GL_FLOAT, ROOF_BUFFER);
        }
        ROOF.set(x, z, 1);
        nextRoofRefresh = time + 0.25f;
    }

    private static void clearExpiredTiles(boolean weather) {
        var entries = UPLOADED.long2ObjectEntrySet().fastIterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (WeatherClient.FRAMES.containsKey(entry.getLongKey())) continue;
            var frame = entry.getValue();
            int x = frame.x() * TILE - originX;
            int z = frame.z() * TILE - originZ;
            if (weather) {
                for (int plane = 0; plane < 3; plane++) {
                    glTexSubImage2D(GL_TEXTURE_2D, 0, x, z + plane * side, TILE, TILE, GL_RGBA, GL_FLOAT, EMPTY_TILE);
                }
                glTexSubImage2D(GL_TEXTURE_2D, 0, x / TILE, clockStart() + z / TILE, 1, 1, GL_RGBA, GL_FLOAT, EMPTY_TILE);
            }
            boolean hadFlux = FLUX_TILES.remove(entry.getLongKey());
            boolean hadRadiation = RADIATION_TILES.remove(entry.getLongKey());
            if (hadFlux || hadRadiation) uploadAtmosphere(x, z, null);
            PRECIPITATING_TILES.remove(entry.getLongKey());
            entries.remove();
        }
    }

    private static void uploadChangedTiles(boolean weather) {
        for (var entry : WeatherClient.FRAMES.long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            WeatherClient.Frame frame = entry.getValue();
            var previous = UPLOADED.get(key);
            if (previous == frame) continue;
            int x = frame.x() * TILE - originX;
            int z = frame.z() * TILE - originZ;
            if (!Arrays.equals(previous == null ? null : previous.flux(), frame.flux())
                    || !Arrays.equals(previous == null ? null : previous.radiation(), frame.radiation())
                    || (WeatherClient.window.localFlux() && frame.flux() != null && previous != null
                    && !Arrays.equals(previous.packedCells(), frame.packedCells()))) {
                if (frame.flux() == null) FLUX_TILES.remove(key);
                else FLUX_TILES.add(key);
                if (frame.radiation() == null) RADIATION_TILES.remove(key);
                else RADIATION_TILES.add(key);
                uploadAtmosphere(x, z, frame);
            }
            UPLOADED.put(key, frame);
            if (!weather) continue;
            upload(x, z, frame.previous());
            upload(x, z + side, frame.values());
            TILE_BUFFER.clear();
            boolean precipitating = false;
            for (int cell = 0; cell < TILE * TILE; cell++) {
                int offset = cell * CELL_STRIDE;
                float previousSnow = frame.previous()[offset + SNOW];
                float latestSnow = frame.values()[offset + SNOW];
                precipitating |= frame.previous()[offset + RAIN] + frame.values()[offset + RAIN]
                        + previousSnow + latestSnow > 0.0f;
                TILE_BUFFER.put(frame.previous()[offset + PRESSURE]).put(frame.values()[offset + PRESSURE])
                        .put(previousSnow).put(latestSnow);
            }
            TILE_BUFFER.flip();
            glTexSubImage2D(GL_TEXTURE_2D, 0, x, z + side * 2, TILE, TILE, GL_RGBA, GL_FLOAT, TILE_BUFFER);
            CLOCK_BUFFER.clear();
            CLOCK_BUFFER.put(frame.arrived()).put(frame.linearRate()).put(frame.dustHalfLifeRate()).put(0.0f).flip();
            glTexSubImage2D(GL_TEXTURE_2D, 0, x / TILE, clockStart() + z / TILE, 1, 1, GL_RGBA, GL_FLOAT, CLOCK_BUFFER);
            // Either snapshot can still contribute precipitation while it blends.
            if (precipitating) PRECIPITATING_TILES.add(key);
            else PRECIPITATING_TILES.remove(key);
        }
    }

    private static void uploadAtmosphere(int x, int z, WeatherClient.Frame frame) {
        if (fluxTexture == 0) {
            fluxTexture = GlStateManager._genTexture();
            GlStateManager._bindTexture(fluxTexture);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            ByteBuffer empty = MemoryUtil.memCalloc(side * side * FLUX_CHANNELS);
            try {
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, side, side, 0, GL_RGBA, GL_UNSIGNED_BYTE, empty);
            } finally {
                MemoryUtil.memFree(empty);
            }
        } else {
            GlStateManager._bindTexture(fluxTexture);
        }
        FLUX_TILE_BUFFER.clear();
        byte[] radiation = frame == null ? null : frame.radiation();
        for (int i = 0; i < TILE * TILE; i++) {
            int source = frame == null ? 0 : WeatherClient.fluxSource(frame, i);
            FLUX_TILE_BUFFER.put((byte) source).put((byte) (source >>> 8)).put((byte) (source >>> 16))
                    .put(radiation == null ? (byte) 0 : radiation[i]);
        }
        FLUX_TILE_BUFFER.flip();
        glTexSubImage2D(GL_TEXTURE_2D, 0, x, z, TILE, TILE, GL_RGBA, GL_UNSIGNED_BYTE, FLUX_TILE_BUFFER);
        GlStateManager._bindTexture(texture);
    }

    private static int clockStart() {
        return side * 3 + ROOF_SIDE;
    }

    private static void upload(int x, int z, float[] values) {
        TILE_BUFFER.clear();
        for (int offset = 0; offset < values.length; offset += CELL_STRIDE) {
            TILE_BUFFER.put(values, offset, TEXTURE_CHANNELS);
        }
        TILE_BUFFER.flip();
        glTexSubImage2D(GL_TEXTURE_2D, 0, x, z, TILE, TILE, GL_RGBA, GL_FLOAT, TILE_BUFFER);
    }
}
