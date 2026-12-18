package art.arcane.auram.weather.client;

import org.junit.Test;

import static org.junit.Assert.*;

public final class StormFlashAtlasTest {
    @Test
    public void flashGridFitsBesideClocksForEverySupportedAtlasSizeAndAlignment() {
        for (int side = 32; side <= 544; side += 16) {
            for (int originX = -208; originX < 0; originX += 16) {
                for (int originZ = 0; originZ < 208; originZ += 16) {
                    var layout = StormFlashAtlas.Layout.of(originX, originZ, side, Math.max(128, side));
                    assertTrue(layout.rows() <= layout.clockColumns());
                    int firstX = Math.floorDiv(originX, 13);
                    int firstZ = Math.floorDiv(originZ, 13);
                    int lastX = Math.floorDiv(originX + side - 1, 13);
                    int lastZ = Math.floorDiv(originZ + side - 1, 13);
                    assertEquals(0, layout.index(firstX - 1, firstZ - 1));
                    assertTrue(layout.index(lastX + 1, lastZ + 1) >= 0);
                    assertEquals(-1, layout.index(firstX - 2, firstZ));
                }
            }
        }
    }
}
