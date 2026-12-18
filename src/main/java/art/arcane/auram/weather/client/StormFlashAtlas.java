package art.arcane.auram.weather.client;

import net.irisshaders.iris.gl.uniform.UniformHolder;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

import static art.arcane.auram.weather.StormFlash.CELL_CHUNKS;
import static net.irisshaders.iris.gl.uniform.UniformUpdateFrequency.PER_FRAME;
import static org.lwjgl.opengl.GL11C.GL_FLOAT;
import static org.lwjgl.opengl.GL11C.GL_RGBA;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11C.glTexSubImage2D;

final class StormFlashAtlas {
    private static final Vector4f GRID = new Vector4f();
    private static FloatBuffer pixels;
    private static int uploadedRevision = -1;

    record Layout(int minX, int minZ, int side, int stride, int clockColumns) {
        static Layout of(int originX, int originZ, int weatherSide, int weatherWidth) {
            int minX = Math.floorDiv(originX, CELL_CHUNKS) - 1;
            int minZ = Math.floorDiv(originZ, CELL_CHUNKS) - 1;
            int maxX = Math.floorDiv(originX + weatherSide - 1, CELL_CHUNKS) + 1;
            int maxZ = Math.floorDiv(originZ + weatherSide - 1, CELL_CHUNKS) + 1;
            int side = Math.max(maxX - minX, maxZ - minZ) + 1;
            int clocks = weatherSide / WeatherClient.TILE;
            return new Layout(minX, minZ, side, weatherWidth - clocks, clocks);
        }

        int rows() {
            return (side * side + stride - 1) / stride;
        }

        int index(int cellX, int cellZ) {
            int column = cellX - minX;
            int row = cellZ - minZ;
            return column < 0 || row < 0 || column >= side || row >= side ? -1 : row * side + column;
        }
    }

    private StormFlashAtlas() {}

    static void uniforms(UniformHolder uniforms) {
        uniforms.uniform4f(PER_FRAME, "auramStormGrid", () -> GRID);
    }

    static void reset() {
        GRID.zero();
    }

    static boolean needsUpload(boolean reallocated, float now) {
        WeatherClient.expireFlashes(now);
        if (WeatherClient.FLASHES.isEmpty()) {
            reset();
            return false;
        }
        return reallocated || WeatherClient.flashRevision != uploadedRevision;
    }

    static void upload(int originX, int originZ, int side, int width, int clockStart) {
        var layout = Layout.of(originX, originZ, side, width);
        int floats = layout.rows() * layout.stride() * 4;
        if (pixels == null || pixels.capacity() < floats) pixels = BufferUtils.createFloatBuffer(floats);
        pixels.clear().limit(floats);
        MemoryUtil.memSet(MemoryUtil.memAddress(pixels), 0, (long) floats * Float.BYTES);
        for (var entry : WeatherClient.FLASHES) {
            var flash = entry.flash();
            int index = layout.index(flash.cellX(), flash.cellZ());
            if (index < 0) continue;
            int offset = index * 4;
            pixels.put(offset, flash.blockX()).put(offset + 1, flash.blockZ())
                    .put(offset + 2, entry.arrived()).put(offset + 3, flash.strength());
        }
        glTexSubImage2D(GL_TEXTURE_2D, 0, layout.clockColumns(), clockStart, layout.stride(), layout.rows(),
                GL_RGBA, GL_FLOAT, pixels);
        GRID.set(layout.minX(), layout.minZ(), layout.side(), layout.stride());
        uploadedRevision = WeatherClient.flashRevision;
    }
}
