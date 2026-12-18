package art.arcane.auram.weather.client;

import net.minecraft.resources.ResourceLocation;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RainAudioTest {
    @Test
    public void mutesAtTheActiveCloudLayersRainCeiling() {
        double ceiling = RainAudio.rainCeiling("420");
        assertEquals(482.0, ceiling, 0);
        assertFalse(RainAudio.isAboveRain(481.99, ceiling));
        assertTrue(RainAudio.isAboveRain(482, ceiling));
        assertTrue(RainAudio.isAboveRain(669, ceiling));
        assertFalse(RainAudio.isAboveRain(669, RainAudio.rainCeiling("700")));
    }

    @Test
    public void leavesAudioAloneWithoutAValidCloudLayer() {
        assertFalse(RainAudio.isAboveRain(669, RainAudio.rainCeiling(null)));
        assertFalse(RainAudio.isAboveRain(669, RainAudio.rainCeiling("invalid")));
        assertFalse(RainAudio.isAboveRain(669, RainAudio.rainCeiling("-Infinity")));
    }

    @Test
    public void filtersOnlyTheTwoVanillaRainEvents() {
        assertTrue(RainAudio.isRain(new ResourceLocation("weather.rain")));
        assertTrue(RainAudio.isRain(new ResourceLocation("weather.rain.above")));
        assertFalse(RainAudio.isRain(new ResourceLocation("entity.lightning_bolt.thunder")));
        assertFalse(RainAudio.isRain(new ResourceLocation("other", "weather.rain")));
    }
}
