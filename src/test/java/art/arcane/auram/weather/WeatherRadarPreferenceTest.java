package art.arcane.auram.weather;

import art.arcane.auram.weather.client.WeatherRadarTexture;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

public class WeatherRadarPreferenceTest {
    @Rule
    public final TemporaryFolder directory = new TemporaryFolder();

    @Test
    public void retainsTheSelectedLayerAndOffAcrossConfigReloads() throws Exception {
        var file = directory.getRoot().toPath().resolve("auram-client.toml");
        var setting = WeatherConfig.RADAR_LAYER;
        var spec = WeatherConfig.CLIENT_SPEC;
        try {
            try (var config = CommentedFileConfig.builder(file).sync().build()) {
                config.load();
                spec.setConfig(config);
                assertEquals(WeatherRadarLayer.OFF, setting.get());
                WeatherRadarTexture.toggle(WeatherRadarLayer.WIND);
            }
            try (var config = CommentedFileConfig.builder(file).sync().build()) {
                config.load();
                spec.setConfig(config);
                assertEquals(WeatherRadarLayer.WIND, setting.get());
                WeatherRadarTexture.toggle(WeatherRadarLayer.FLUX);
                assertEquals(WeatherRadarLayer.OFF, WeatherRadarTexture.visibleLayer());
            }
            try (var config = CommentedFileConfig.builder(file).sync().build()) {
                config.load();
                spec.setConfig(config);
                assertEquals(WeatherRadarLayer.FLUX, setting.get());
                WeatherRadarTexture.toggle(WeatherRadarLayer.FLUX);
            }
            try (var config = CommentedFileConfig.builder(file).sync().build()) {
                config.load();
                spec.setConfig(config);
                assertEquals(WeatherRadarLayer.OFF, setting.get());
            }
        } finally {
            spec.setConfig(null);
        }
    }
}
