package art.arcane.auram.weather;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public final class StormFlashTest {
    private static final ResourceLocation OVERWORLD = ResourceLocation.fromNamespaceAndPath("minecraft", "overworld");


    @Test
    public void schedulesOnlyInHeavyPrecipitationAtTheSelectedCenter() {
        int flashes = 0;
        for (long tick = 0; tick < 4800; tick++) {
            var flash = StormFlashScheduler.candidate(OVERWORLD, 459L, tick, 1, -3, 5,
                    (chunkX, chunkZ) -> 1f);
            if (flash == null) continue;
            assertEquals(tick, flash.gameTick());
            assertEquals(-3, flash.cellX());
            assertEquals(5, flash.cellZ());
            assertEquals(1f, flash.strength(), 0f);
            assertEquals(flash, StormFlashScheduler.candidate(OVERWORLD, 459L, tick, 1, -3, 5,
                    (chunkX, chunkZ) -> 1f));
            assertNull(StormFlashScheduler.candidate(OVERWORLD, 459L, tick, 1, -3, 5,
                    (chunkX, chunkZ) -> 0.7f));
            assertNull(StormFlashScheduler.candidate(OVERWORLD, 459L, tick + 1, 1, -3, 5,
                    (chunkX, chunkZ) -> 1f));
            flashes++;
        }
        assertTrue(flashes > 0);
    }

    @Test
    public void overlappingPlayerViewsDoNotDuplicateTheServerEvent() {
        var scheduler = new StormFlashScheduler();
        var firstView = new StormFlashScheduler.View(null, -3, 5, -3, 5);
        var secondView = new StormFlashScheduler.View(null, -3, 5, -2, 5);
        var selected = new ArrayList<StormFlash>();
        for (long tick = 0; tick < 4800; tick++) {
            scheduler.select(List.of(firstView, secondView), OVERWORLD, 459L, tick, 1,
                    (chunkX, chunkZ) -> 1f, selected::add);
        }
        assertTrue(selected.stream().anyMatch(flash -> flash.cellX() == -3));
        assertTrue(selected.stream().anyMatch(flash -> flash.cellX() == -2));
        assertEquals((long) selected.size(), selected.stream().distinct().count());
    }

    @Test
    public void interpolatesBetweenChunkCentersAcrossWorldZero() {
        StormFlashScheduler.Precipitation field = (chunkX, chunkZ) -> chunkX == -1 && chunkZ == -1 ? 1f : 0f;
        assertEquals(1f, StormFlashScheduler.precipitationAt(-8, -8, field), 0f);
        assertEquals(0.25f, StormFlashScheduler.precipitationAt(0, 0, field), 0f);
        assertEquals(0f, StormFlashScheduler.precipitationAt(8, 8, field), 0f);
    }

    @Test
    public void remoteViewCanSeeDistantFlashesButNotOtherPlayersWholeWindows() {
        var view = new StormFlashScheduler.View(null, StormFlashScheduler.View.minCell(0, 64),
                StormFlashScheduler.View.minCell(0, 64), StormFlashScheduler.View.maxCell(0, 64),
                StormFlashScheduler.View.maxCell(0, 64));
        assertTrue(view.sees(3, -3));
        assertFalse(view.sees(7, 0));
        assertFalse(view.sees(0, -7));
    }

    @Test
    public void packetPreservesDimensionTickLocationAndStrength() {
        var dimension = ResourceLocation.fromNamespaceAndPath("ad_astra", "glacio");
        var flash = new StormFlash(dimension, 1L << 33, -29_999_900, 524, 0.625f);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            flash.encode(buffer);
            assertEquals(flash, StormFlash.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }
}
