package art.arcane.auram.weather;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

public final class WeatherConfig {
    public static final ForgeConfigSpec.EnumValue<WeatherRadarLayer> RADAR_LAYER;
    public static final ForgeConfigSpec.BooleanValue RADIATION_RADAR;
    public static final ForgeConfigSpec.BooleanValue RADIATION_CLICKS;
    public static final ForgeConfigSpec CLIENT_SPEC;
    private static Server server;
    private static ForgeConfigSpec serverSpec;
    private static String serverFile;

    static {
        var builder = new ForgeConfigSpec.Builder();
        RADAR_LAYER = builder.comment("Selected weather overlay for the fullscreen map and minimap.")
                .defineEnum("weatherRadarLayer", WeatherRadarLayer.OFF,
                        java.util.EnumSet.complementOf(java.util.EnumSet.of(WeatherRadarLayer.RADIATION)));
        RADIATION_RADAR = builder.comment("Show Fallout Survey on both maps, even with Flux Radar on.")
                .define("radiationRadar", true);
        RADIATION_CLICKS = builder.comment("Click when approaching fallout with Fallout Survey II.")
                .define("radiationClicks", true);
        CLIENT_SPEC = builder.build();
    }

    private WeatherConfig() {}

    public static final class Server {
        final ForgeConfigSpec.BooleanValue weatherEnabled;
        final ForgeConfigSpec.IntValue weatherRadius;
        final ForgeConfigSpec.IntValue weatherIntervalMillis;
        final ForgeConfigSpec.IntValue weatherChasePercent;

        public Server(ForgeConfigSpec.Builder builder) {
            builder.push("weather");
            weatherEnabled = builder.define("enabled", true);
            weatherRadius = builder.comment("Radius in chunks around each player in the Overworld, Twilight Forest, or Atum.")
                    .defineInRange("radius", 64, 5, 256);
            weatherIntervalMillis = builder.comment("Weather pass deadline and interval, in milliseconds.")
                    .defineInRange("intervalMillis", 1000, 250, 10000);
            weatherChasePercent = builder.comment("Percent of the distance to the target covered per second.")
                    .defineInRange("chasePercent", 15, 1, 100);
            builder.pop();
        }
    }

    public static void registerServer(FMLJavaModLoadingContext context, Server settings, ForgeConfigSpec spec, String file) {
        server = settings;
        serverSpec = spec;
        serverFile = file;
        context.getModEventBus().addListener(WeatherSettings::reload);
        context.registerConfig(ModConfig.Type.SERVER, spec, file);
    }

    static Server server() { return server; }
    static ForgeConfigSpec serverSpec() { return serverSpec; }
    static String serverFile() { return serverFile; }
}
