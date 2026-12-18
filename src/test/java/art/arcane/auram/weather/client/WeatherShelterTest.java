package art.arcane.auram.weather.client;

import org.junit.Test;

import java.util.OptionalInt;

import static org.junit.Assert.*;

public final class WeatherShelterTest {
    @Test
    public void narrowOpeningDoesNotMakeTheRoomOutdoors() {
        var shelter = WeatherShelter.sample(0.5d, 0.5d, 64d, 65.62d,
                (columnX, columnZ) -> OptionalInt.of(columnX == 0 && columnZ == 0 ? 64 : 67));
        assertEquals(8f / 9f, shelter.cover(), 0.00001f);
        assertEquals(8f / 9f, shelter.indoorRain(), 0.00001f);
        assertEquals(1f / 9f, shelter.heavyGround(), 0.00001f);
        assertEquals(0f, shelter.heavyAir(), 0f);
    }

    @Test
    public void roofEdgeCrossfadesAcrossThreeBlocksWithoutAJumpAtWorldZero() {
        WeatherShelter.SurfaceHeight roof = (columnX, columnZ) -> OptionalInt.of(columnX >= 0 ? 67 : 64);
        assertEquals(0f, WeatherShelter.sample(-1.5d, 0.5d, 64, 65.62, roof).cover(), 0f);
        assertEquals(0.5f, WeatherShelter.sample(0d, 0.5d, 64, 65.62, roof).cover(), 0.00001f);
        assertEquals(1f, WeatherShelter.sample(1.5d, 0.5d, 64, 65.62, roof).cover(), 0f);
        float before = WeatherShelter.sample(-0.01d, 0.5d, 64, 65.62, roof).cover();
        float after = WeatherShelter.sample(0.01d, 0.5d, 64, 65.62, roof).cover();
        assertEquals(0.02d / 3d, after - before, 0.00001d);
    }

    @Test
    public void coverAlsoChangesContinuouslyWhenMovingVertically() {
        WeatherShelter.SurfaceHeight floor = (columnX, columnZ) -> OptionalInt.of(66);
        var below = WeatherShelter.sample(0.5d, 0.5d, 64, 65.9d, floor);
        var above = WeatherShelter.sample(0.5d, 0.5d, 64, 66.1d, floor);
        assertTrue(below.cover() > 0.5f && below.cover() < 1f);
        assertTrue(above.cover() < 0.5f && above.cover() > 0f);
    }

    @Test
    public void unloadedNeighborsAreNeitherOpenSkyNorARoof() {
        var partial = WeatherShelter.sample(0.5d, 0.5d, 64, 65.62,
                (columnX, columnZ) -> columnX == 0 ? OptionalInt.of(67) : OptionalInt.empty());
        assertEquals(1f, partial.cover(), 0f);
        assertEquals(1f, partial.indoorRain(), 0f);
        assertSame(WeatherShelter.UNAVAILABLE, WeatherShelter.sample(0.5d, 0.5d, 64, 65.62,
                (columnX, columnZ) -> OptionalInt.empty()));
    }
}
