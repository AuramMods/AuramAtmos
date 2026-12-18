package art.arcane.auram.weather;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.config.ConfigTracker;
import net.minecraftforge.fml.event.config.ModConfigEvent;

import java.nio.file.Path;

record WeatherSettings(boolean enabled, int radius, int intervalMillis, double chase) {
    private static volatile WorldSettings world;

    private record WorldSettings(MinecraftServer server, Path file, WeatherSettings settings) {}

    static void start(MinecraftServer server) {
        var config = WeatherConfig.server();
        var settings = new WeatherSettings(config.weatherEnabled.get(), config.weatherRadius.get(),
                config.weatherIntervalMillis.get(), config.weatherChasePercent.get() / 100.0);
        var file = ConfigTracker.INSTANCE.fileMap().get(WeatherConfig.serverFile()).getFullPath().toAbsolutePath().normalize();
        world = new WorldSettings(server, file, settings);
    }

    static WeatherSettings forServer(MinecraftServer server) {
        WorldSettings current = world;
        return current != null && current.server == server ? current.settings : null;
    }

    static void stop(MinecraftServer server) {
        WorldSettings current = world;
        if (current != null && current.server == server) {
            world = null;
        }
    }

    static void reload(ModConfigEvent.Reloading event) {
        WorldSettings current = world;
        var config = event.getConfig();
        if (current == null || config.getSpec() != WeatherConfig.serverSpec()
                || !(config.getConfigData() instanceof CommentedFileConfig data)
                || !current.file.equals(data.getNioPath().toAbsolutePath().normalize())) {
            return;
        }
        // Forge can replace its shared config with in-memory defaults during local login.
        // The weather server retains its own snapshot of the file-backed settings.
        int radius = data.getInt("weather.radius");
        int interval = data.getInt("weather.intervalMillis");
        int chasePercent = data.getInt("weather.chasePercent");
        boolean enabled = Boolean.TRUE.equals(data.get("weather.enabled"));
        if (world == current) {
            world = new WorldSettings(current.server, current.file,
                    new WeatherSettings(enabled, radius, interval, chasePercent / 100.0));
        }
    }
}
