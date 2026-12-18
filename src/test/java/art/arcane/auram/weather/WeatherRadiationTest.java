package art.arcane.auram.weather;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WeatherRadiationTest {
    private static final List<WeatherSweep.Center> PLAYERS = List.of(new WeatherSweep.Center(0, 0));
    private static final WeatherModel.Wind EAST = new WeatherModel.Wind(1, 0);
    private static final WeatherModel.Wind CALM = new WeatherModel.Wind(0, 0);
    private static final double HARMFUL = 0.01;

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
