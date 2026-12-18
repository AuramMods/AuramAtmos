package art.arcane.auram.weather.client;

import art.arcane.auram.field.PortalFieldNetwork.WeatherFrame;
import art.arcane.auram.field.PortalFieldNetwork.WeatherRegion;
import art.arcane.auram.field.client.VoxelTextureUpload;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.LinkedHashMap;

import static org.lwjgl.opengl.GL30C.*;

/** Uploads changed destination weather squares, with one slot shared by every path into a column. */
public final class PortalWeatherAtlas implements AutoCloseable {
    private static final int SLOTS = 128;
    private static final int SIDE = WeatherFrame.SIDE;
    private final LinkedHashMap<WeatherRegion, Tile> tiles = new LinkedHashMap<>(16, 0.75f, true);
    private int texture;

    public int[] visible(ResourceLocation dimension, BlockPos exit) {
        var region = WeatherRegion.at(dimension, exit);
        var weather = PortalWeatherClient.weather(region);
        if (weather == null) return null;
        var tile = tiles.get(region);
        if (tile == null) {
            int slot = tiles.size();
            if (slot == SLOTS) {
                var oldest = tiles.values().iterator();
                slot = oldest.next().row / SIDE;
                oldest.remove();
            }
            tile = new Tile(slot * SIDE);
            tiles.put(region, tile);
        }
        if (tile.uploaded != weather) upload(tile, weather);
        return tile.address;
    }

    private void upload(Tile tile, WeatherFrame weather) {
        if (texture == 0) {
            texture = glGenTextures();
            VoxelTextureUpload.withUnpackState2D(texture, () -> {
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_R32UI, SIDE, SIDE * SLOTS, 0, GL_RED_INTEGER, GL_UNSIGNED_INT,
                        (IntBuffer) null);
            });
        }
        try (var stack = MemoryStack.stackPush()) {
            var pixels = stack.mallocInt(SIDE * SIDE).put(weather.cells()).flip();
            VoxelTextureUpload.withUnpackState2D(texture, () ->
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, tile.row, SIDE, SIDE, GL_RED_INTEGER, GL_UNSIGNED_INT, pixels));
        }
        tile.uploaded = weather;
        var region = weather.region();
        tile.address = new int[] {(region.x() - WeatherFrame.RADIUS) << 4, (region.z() - WeatherFrame.RADIUS) << 4,
                tile.row, weather.dust() ? 1 : 0};
    }

    public int texture() {
        return texture;
    }

    @Override
    public void close() {
        glDeleteTextures(texture);
        texture = 0;
        tiles.clear();
    }

    private static final class Tile {
        private final int row;
        private WeatherFrame uploaded;
        private int[] address;

        private Tile(int row) {
            this.row = row;
        }
    }
}
