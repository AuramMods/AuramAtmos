package art.arcane.auram.weather;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WeatherRadiationTest {
    private static final List<WeatherSweep.Center> PLAYERS = List.of(new WeatherSweep.Center(0, 0));
    private static final WeatherModel.Wind EAST = new WeatherModel.Wind(1, 0);
    private static final WeatherModel.Wind CALM = new WeatherModel.Wind(0, 0);
    private static final double HARMFUL = 0.01;

    @Test
    public void filteringAPlumeDoesNotEraseItsSourceOrPersistAfterPowerLoss() {
        var field = new WeatherRadiation();
        long target = WeatherSweep.key(2, 0);
        long source = WeatherSweep.key(0, 0);
        field.capture(0, 0, 1, true);
        field.capture(2, 0, 0, true);
        field.filters(Map.of(target, 1.0, source, 1.0));
        field.update(PLAYERS, 16, HARMFUL, key -> EAST);
        assertEquals(0, field.exposure(target), 0);
        assertEquals(0, field.snapshot().visual(target));
        assertEquals(1, field.snapshot().survey().get(target));
        assertTrue(field.snapshot().visual(source) > 0);
        field.filters(Map.of());
        assertTrue(field.exposure(target) > HARMFUL);
        field.update(PLAYERS, 16, HARMFUL, key -> EAST);
        assertTrue(field.snapshot().visual(target) > 0);
        assertEquals(field.exposure(target), field.snapshot().rate(target), 0);
    }

    @Test
    public void aNewFrameDoesNotRecertifyOldNativeReadings() {
        var time = new AtomicLong();
        var field = new WeatherRadiation(time::get);
        long source = WeatherSweep.key(0, 0);
        field.capture(0, 0, 1, true);
        field.capture(1, 0, 0, true);
        field.update(PLAYERS, 16, HARMFUL, key -> CALM);
        assertEquals(2, field.snapshot().survey().size());
        time.set(31_000_000_000L);
        field.capture(1, 0, 0, true);
        field.update(PLAYERS, 16, HARMFUL, key -> CALM);
        assertEquals(0, field.snapshot().survey().get(source));
        assertEquals(1, field.snapshot().survey().size());
        assertEquals(1, field.snapshot().nativeRates().get(source), 0);
        field.capture(0, 0, 1, true);
        field.update(PLAYERS, 16, HARMFUL, key -> CALM);
        assertEquals(1, field.snapshot().survey().get(source));
    }

    @Test
    public void surveyTracksCleanGroundWindTurnsAndMissingCoverageWithoutChangingExposure() {
        var field = new WeatherRadiation();
        long source = WeatherSweep.key(0, 0);
        long downwind = WeatherSweep.key(2, 0);
        long clean = WeatherSweep.key(-12, 2);
        field.capture(0, 0, 1, true);
        field.capture(2, 0, 0, true);
        field.capture(-12, 2, 0, true);
        field.update(PLAYERS, 16, HARMFUL, key -> EAST);
        var first = field.snapshot();
        assertEquals(1, first.nativeRates().get(source), 0);
        assertEquals(2, first.survey().get(source));
        assertTrue(first.visual(downwind) > 0);
        assertEquals(2, first.survey().get(downwind));
        assertEquals(1, first.survey().get(clean));
        assertEquals(0, first.visual(clean));
        assertEquals(0, first.survey().get(WeatherSweep.key(-12, 3)));
        assertTrue(first.current(first.captured() + 1_000_000_000L, 1000));
        assertFalse(first.current(first.captured() + 6_000_000_000L, 1000));
        field.capture(2, 0, 0, false);
        field.update(PLAYERS, 16, HARMFUL, key -> new WeatherModel.Wind(-1, 0));
        assertEquals(6, field.snapshot().survey().get(source));
        assertEquals(0, field.snapshot().survey().get(downwind));
        assertTrue(field.snapshot().visual(downwind) > 0);
        field.update(PLAYERS, 16, HARMFUL, key -> CALM);
        assertEquals(1, field.snapshot().survey().get(source));
        field.update(PLAYERS, 16, 0, key -> EAST);
        assertTrue(field.snapshot().survey().isEmpty());
    }

    @Test
    public void transportsDownwindWithAnEightChunkTaper() {
        var field = new WeatherRadiation();
        field.capture(0, 0, 1, true);
        for (int i = 0; i < 20; i++) {
            field.update(PLAYERS, 16, HARMFUL, key -> EAST);
        }
        var snapshot = field.snapshot();
        assertTrue(rate(snapshot, 3, 0) > rate(snapshot, -3, 0));
        assertTrue(rate(snapshot, 3, 0) > rate(snapshot, 7, 0));
        assertTrue(rate(snapshot, 7, 0) > 0);
        assertEquals(0, rate(snapshot, 8, 0), 0);
        assertEquals(0, rate(snapshot, 6, 6), 0);
        assertTrue(snapshot.visual(WeatherSweep.key(0, 0)) > 0);
        assertTrue(snapshot.visual(WeatherSweep.key(3, 0)) > 0);
        assertEquals(0, snapshot.visual(WeatherSweep.key(7, 0)));
    }

    @Test
    public void sourceRemovalMovesTheRemainingPlumeAndEventuallyClearsIt() {
        var field = new WeatherRadiation();
        field.capture(0, 0, 1, true);
        field.update(PLAYERS, 16, HARMFUL, key -> CALM);
        double previousFringe = rate(field.snapshot(), 5, 0);
        field.capture(0, 0, 0, true);
        for (int i = 0; i < 8; i++) {
            field.update(PLAYERS, 16, HARMFUL, key -> EAST);
        }
        assertTrue(rate(field.snapshot(), 5, 0) > previousFringe);
        assertTrue(rate(field.snapshot(), 0, 0) < 0.35);
        for (int i = 0; i < 800; i++) {
            field.update(PLAYERS, 16, HARMFUL, key -> EAST);
        }
        assertFalse(field.snapshot().hasVisualField());
        assertEquals(0, rate(field.snapshot(), 3, 0), 0);
    }

    @Test
    public void unloadingErodesAStaleReadingAndLowRatesStayUncolored() {
        var field = new WeatherRadiation();
        field.capture(0, 0, HARMFUL * 0.5, true);
        field.update(PLAYERS, 16, HARMFUL, key -> CALM);
        double loadedRate = rate(field.snapshot(), 0, 0);
        assertTrue(loadedRate > 0);
        assertEquals(0, field.snapshot().visual(WeatherSweep.key(0, 0)));
        field.capture(0, 0, HARMFUL * 0.5, false);
        field.update(PLAYERS, 16, HARMFUL, key -> CALM);
        assertTrue(rate(field.snapshot(), 0, 0) < loadedRate);
        field.pause();
        assertEquals(0, rate(field.snapshot(), 0, 0), 0);
    }

    private static double rate(WeatherRadiation.Snapshot snapshot, int x, int z) {
        return snapshot.rate(WeatherSweep.key(x, z));
    }
}
