package art.arcane.auram.weather.client;

import art.arcane.auram.atmos.AuramAtmos;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.sound.PlaySoundEvent;
import net.minecraftforge.client.event.sound.PlayStreamingSourceEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT)
public final class RainAudio {
    static final ResourceLocation RAIN = ResourceLocation.fromNamespaceAndPath("minecraft", "weather.rain");
    private static final ResourceLocation RAIN_ABOVE = new ResourceLocation("weather.rain.above");
    private static final double AURAM_BLISS_RAIN_TOP_OFFSET = 62.0;
    private static double ceiling = Double.POSITIVE_INFINITY;

    public record Context(Vec3 listener, float precipitation, double ceiling) {
        public boolean aboveRain() {
            return isAboveRain(listener.y, ceiling);
        }
    }

    private RainAudio() {}

    public static void setCloudLayerHeight(String height) {
        ceiling = rainCeiling(height);
    }

    static double rainCeiling(String height) {
        if (height != null) {
            try {
                double base = Double.parseDouble(height);
                if (Double.isFinite(base)) return base + AURAM_BLISS_RAIN_TOP_OFFSET;
            } catch (NumberFormatException ignored) {
                return Double.POSITIVE_INFINITY;
            }
        }
        return Double.POSITIVE_INFINITY;
    }

    static boolean isRain(ResourceLocation sound) {
        return RAIN.equals(sound) || RAIN_ABOVE.equals(sound);
    }

    static boolean isAboveRain(double listenerHeight, double rainCeiling) {
        return listenerHeight >= rainCeiling;
    }

    static boolean aboveRain(double listenerHeight) {
        return isAboveRain(listenerHeight, ceiling);
    }

    public static Context context() {
        if (!WeatherClient.hasWeather()) return null;
        var camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return null;
        var listener = camera.getPosition();
        return new Context(listener, WeatherClient.precipitation(listener.x, listener.z), ceiling);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlaySound(PlaySoundEvent event) {
        if (!isRain(event.getOriginalSound().getLocation())) return;
        if (event.getOriginalSound() instanceof AtmosphereSound sound && sound.track == AtmosphereSound.Track.VANILLA_RAIN) return;
        if (AtmosphereAudio.replacesRain()) {
            event.setSound(null);
            return;
        }
        if (!Double.isFinite(ceiling)) return;
        var context = context();
        if (context != null && context.aboveRain()) {
            event.setSound(null);
        }
    }

    @SubscribeEvent
    public static void onRainSourceReady(PlayStreamingSourceEvent event) {
        if (event.getSound() instanceof AtmosphereSound sound && sound.track == AtmosphereSound.Track.VANILLA_RAIN) {
            sound.startFade();
        }
    }
}
