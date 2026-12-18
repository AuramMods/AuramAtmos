package art.arcane.auram.weather;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class FluxVisualTest {
    @Test
    public void calmFluxTapersToZeroEightBlocksOutsideTheMeasuredChunk() {
        int source = FluxVisual.encode(255, 0);
        assertEquals(1f, FluxVisual.sample(source, 7f, 7f), 0f);
        assertEquals(0.5f, FluxVisual.sample(source, 12f, 0f), 0f);
        assertEquals(FluxVisual.sample(source, 12f, 0f), FluxVisual.sample(source, -12f, 0f), 0f);
        assertEquals(0f, FluxVisual.sample(source, 16f, 0f), 0f);
        assertEquals(0f, FluxVisual.sample(source, 14f, 14f), 0f);
    }

    @Test
    public void windFavorsTheDownwindFringeAndNeverExtendsTheMaximumReach() {
        int east = FluxVisual.encode(255, WeatherCellEncoding.encodeWind(new WeatherModel.Wind(1f, 0f)));
        assertTrue(FluxVisual.sample(east, 13f, 0f) > 0f);
        assertEquals(0f, FluxVisual.sample(east, -13f, 0f), 0f);
        assertEquals(1f, FluxVisual.sample(east, 0f, 0f), 0f);
        assertEquals(0f, FluxVisual.sample(east, 16f, 0f), 0f);
    }
}
