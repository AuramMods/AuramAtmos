package art.arcane.auram.atmos;

import art.arcane.auram.field.FieldNetwork;
import art.arcane.auram.field.PortalFieldNetwork;
import art.arcane.auram.light.LightNetwork;
import art.arcane.auram.rf.RfNetwork;
import art.arcane.auram.vapor.VaporNetwork;
import art.arcane.auram.weather.WeatherConfig;
import art.arcane.auram.weather.WeatherNetwork;
import art.arcane.auram.wind.WindNetwork;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLLoader;

@Mod(AuramAtmos.MODID)
public final class AuramAtmos {
    public static final String MODID = "auramatmos";
    public static final String NAMESPACE = "auram";

    public AuramAtmos(FMLJavaModLoadingContext context) {
        context.registerConfig(ModConfig.Type.CLIENT, WeatherConfig.CLIENT_SPEC, "auram-client.toml");
        if (FMLLoader.getLoadingModList().getModFileById("auram") == null) {
            var server = new ForgeConfigSpec.Builder().configure(WeatherConfig.Server::new);
            WeatherConfig.registerServer(context, server.getLeft(), server.getRight(), "auramatmos-server.toml");
        }
        VaporNetwork.register();
        WindNetwork.register();
        LightNetwork.register();
        RfNetwork.register();
        FieldNetwork.register();
        PortalFieldNetwork.register();
        WeatherNetwork.register();
    }
}
