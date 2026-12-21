package art.arcane.auram.weather.client;

import art.arcane.auram.weather.WeatherNetwork;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

public class FalloutSurveyTest {
    private final FalloutSurvey survey = new FalloutSurvey();
    private final byte[] radiation = new byte[256];
    private final byte[] coverage = new byte[256];

    private WeatherNetwork.Tile sample(int column) {
        return new WeatherNetwork.Tile(10, column, 0, new int[256], null, radiation.clone(), coverage.clone());
    }

    @Test
    public void cleanAndMissingAreDistinctAndStripesLeaveFluxVisible() {
        coverage[0] = 1;
        coverage[1] = 2;
        radiation[1] = (byte) 192;
        survey.accept(sample(-1), 0, 1);
        assertEquals(-1, survey.read(-15, 0, 1));
        survey.accept(sample(-1), 1, 2);
        assertEquals(0, survey.read(-16, 0, 2));
        assertEquals(192, survey.read(-15, 0, 2));
        assertEquals(-1, survey.read(-14, 0, 2));
        int flux = WeatherRadarTexture.fluxPixel(new int[]{210}, 1, .5f, .5f, 8, false);
        assertNotEquals(0, flux);
        assertEquals(flux, FalloutSurvey.overlay(0, 0, 0, 8, flux));
        assertEquals(flux, FalloutSurvey.overlay(192, 0, 2, 8, flux));
        int stripe = FalloutSurvey.overlay(192, 0, 0, 8, flux);
        assertNotEquals(flux, stripe);
        assertTrue((stripe >> 8 & 255) < (FalloutSurvey.overlay(10, 0, 0, 8, flux) >> 8 & 255));
        assertNotEquals(stripe, FalloutSurvey.overlay(-1, 0, 0, 8, flux));
        assertEquals(-1, survey.read(-15, 0, 14));
        survey.accept(sample(-1), 1, 15);
        survey.retain((column, row) -> column == 0);
        assertEquals(-1, survey.read(-15, 0, 15));
    }

    @Test
    public void confirmsDriftAcrossTileSeamAndStopsAfterWindTurnOrSignalLoss() {
        coverage[15] = 2;
        radiation[15] = 100;
        survey.accept(sample(-1), 2, 0);
        coverage[0] = 1;
        survey.accept(sample(0), 2, 1);
        coverage[0] = 2;
        radiation[0] = 40;
        survey.accept(sample(0), 2, 2);
        assertEquals(1, survey.read(0, 0, 2) >> 8);
        assertEquals(40, survey.read(0, 0, 7));
        coverage[0] = 6;
        radiation[0] = 50;
        survey.accept(sample(0), 2, 8);
        assertEquals(50, survey.read(0, 0, 8));
        coverage[0] = 2;
        survey.accept(sample(0), 2, 9);
        assertEquals(50, survey.read(0, 0, 9));
        survey.accept(new WeatherNetwork.Tile(10, 0, 0, new int[256], null, radiation), 2, 10);
        assertEquals(-1, survey.read(0, 0, 10));
    }

    @Test
    public void clicksBeforeEntryOnlyOnApproachAndNeverFromStaleData() {
        coverage[2] = 1;
        radiation[2] = 20;
        survey.accept(sample(0), 2, 0);
        assertFalse(survey.warn(0, 8, 1));
        assertTrue(survey.warn(9, 8, 2));
        assertFalse(survey.warn(10, 8, 2.2f));
        assertFalse(survey.warn(10, 8, 5));
        assertFalse(survey.warn(9, 8, 6));
        assertTrue(survey.warn(26, 8, 7));
        assertFalse(survey.warn(30, 8, 12));
        survey.reset();
        assertFalse(survey.warn(32, 8, 13));
    }

    @Test
    public void diagonalCrossingChecksTheShortSegmentInEachChunk() {
        var grid = new int[49];
        Arrays.fill(coverage, (byte) 1);
        coverage[3 * 16 + 4] = 0;
        survey.accept(sample(0), 3, 0);
        survey.mark(5, 4);
        assertEquals(FalloutSurvey.Route.PARTIAL, survey.snapshot(grid, 3, 3, 3, 3, 1));
        assertEquals(-1, grid[25]);
        assertTrue((grid[32] & FalloutSurvey.DIRECT) != 0);
        survey.mark(3, 3);
        assertEquals(FalloutSurvey.Route.DIRECT_ONLY, survey.snapshot(grid, 3, 3, 3, 3, 1));
        survey.mark(3, 0);
        assertEquals(FalloutSurvey.Route.DIRECT_ONLY, survey.snapshot(grid, 3, 3, 3, 3, 1));
        assertTrue((grid[3] & FalloutSurvey.DIRECT) != 0);
    }

    @Test
    public void plotsDetourAndBreaksCrossingAtUnknownCellsWithoutBridgingGaps() {
        var grid = new int[49];
        Arrays.fill(coverage, (byte) 1);
        radiation[3 * 16 + 4] = 80;
        survey.accept(sample(0), 3, 0);
        assertTrue(survey.mark(6, 3));
        assertEquals(FalloutSurvey.Route.NONE, survey.snapshot(grid, 3, 3, 3, 2, 1));
        assertEquals(80, grid[25]);
        assertEquals(FalloutSurvey.Route.DETOUR_FOUND, survey.snapshot(grid, 3, 3, 3, 3, 1));
        assertEquals(80 | FalloutSurvey.DIRECT, grid[25]);
        assertTrue((grid[27] & FalloutSurvey.MARK) != 0);
        assertTrue((grid[18] & FalloutSurvey.DETOUR) != 0 || (grid[32] & FalloutSurvey.DETOUR) != 0);
        coverage[3 * 16 + 4] = 0;
        survey.accept(sample(0), 3, 2);
        assertEquals(FalloutSurvey.Route.PARTIAL, survey.snapshot(grid, 3, 3, 3, 3, 3));
        assertEquals(-1, grid[25]);
        for (int row = 0; row < 7; row++) coverage[row * 16 + 4] = 0;
        survey.accept(sample(0), 3, 4);
        assertEquals(FalloutSurvey.Route.MISSING, survey.snapshot(grid, 3, 3, 3, 3, 4));
        assertFalse(Arrays.stream(grid).anyMatch(value -> value >= 0 && (value & FalloutSurvey.DETOUR) != 0));
        assertEquals(FalloutSurvey.Route.MISSING, survey.snapshot(grid, 3, 3, 3, 3, 16));
        assertTrue(Arrays.stream(grid).allMatch(value -> value == -1));
        assertFalse(survey.mark(6, 3));
        survey.mark(5, 4);
        survey.reset();
        assertEquals(FalloutSurvey.Route.NONE, survey.snapshot(grid, 3, 3, 3, 3, 17));
    }
}
