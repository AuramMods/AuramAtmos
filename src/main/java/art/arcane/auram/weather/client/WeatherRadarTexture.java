package art.arcane.auram.weather.client;

import art.arcane.auram.atmos.AuramAtmos;
import art.arcane.auram.weather.WeatherConfig;
import art.arcane.auram.atmos.client.AtmosClient;
import art.arcane.auram.weather.FluxVisual;
import art.arcane.auram.weather.WeatherCellEncoding;
import art.arcane.auram.weather.WeatherNetwork;
import art.arcane.auram.weather.WeatherRadarLayer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.IOException;

/** Shared colorized weather snapshot for the fullscreen map and minimap. */
@Mod.EventBusSubscriber(modid = AuramAtmos.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class WeatherRadarTexture {
    private static final ResourceLocation LOCATION = ResourceLocation.fromNamespaceAndPath(AuramAtmos.NAMESPACE, "weather_radar");
    private static final long REFRESH_NANOS = 2_000_000_000L;
    private static final int MAX_ALPHA = 204;
    private static ShaderInstance mapShader;
    private static DynamicTexture texture;
    private static int[] cells;
    private static int[] readings;
    private static FalloutSurvey.Route route = FalloutSurvey.Route.NONE;
    private static int rasterSide;
    private static WeatherNetwork.Window sampled;
    private static WeatherRadarLayer sampledLayer;
    private static long nextRefresh;

    private WeatherRadarTexture() {}

    @SubscribeEvent
    public static void registerShader(RegisterShadersEvent event) throws IOException {
        event.registerShader(new ShaderInstance(event.getResourceProvider(), LOCATION, DefaultVertexFormat.POSITION_TEX),
                loaded -> mapShader = loaded);
    }

    public static void drawMapPixels(GuiGraphics graphics, int side) {
        if (mapShader == null) {
            graphics.blit(LOCATION, 0, 0, side, side, 0f, 0f, rasterSide, rasterSide, rasterSide, rasterSide);
            return;
        }
        mapShader.safeGetUniform("BlocksPerSample").set(16f * (2 * sampled.radius() + 1) / rasterSide);
        RenderSystem.setShader(() -> mapShader);
        RenderSystem.setShaderTexture(0, LOCATION);
        var pose = graphics.pose().last().pose();
        var tessellator = Tesselator.getInstance();
        var buffer = tessellator.getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        buffer.vertex(pose, 0, 0, 0).uv(0, 0).endVertex();
        buffer.vertex(pose, 0, side, 0).uv(0, 1).endVertex();
        buffer.vertex(pose, side, side, 0).uv(1, 1).endVertex();
        buffer.vertex(pose, side, 0, 0).uv(1, 0).endVertex();
        tessellator.end();
    }

    public static void toggle(WeatherRadarLayer requested) {
        if (requested == WeatherRadarLayer.RADIATION) {
            var preference = WeatherConfig.RADIATION_RADAR;
            preference.set(!preference.get());
            preference.save();
            release();
            return;
        }
        var preference = WeatherConfig.RADAR_LAYER;
        var layer = preference.get() == requested ? WeatherRadarLayer.OFF : requested;
        preference.set(layer);
        preference.save();
        if (layer == WeatherRadarLayer.OFF) release();
    }

    public static boolean canUse(WeatherRadarLayer layer) {
        if (layer == WeatherRadarLayer.RADIATION) return WeatherClient.surveyRank() > 0;
        return AtmosClient.canUse(layer);
    }

    public static boolean showFallout() {
        return WeatherClient.surveyRank() > 0 && WeatherConfig.RADIATION_RADAR.get();
    }

    public static boolean mark(int column, int row) {
        if (!showFallout() || WeatherClient.surveyRank() < 3) return false;
        boolean marked = WeatherClient.SURVEY.mark(column, row);
        nextRefresh = 0;
        return marked;
    }

    public static String routeKey() {
        return "auram.map.radar.radiation." + route.name().toLowerCase(java.util.Locale.ROOT);
    }

    public static WeatherRadarLayer visibleLayer() {
        var layer = WeatherConfig.RADAR_LAYER.get();
        return canUse(layer) && layer.available(WeatherClient.hasDustWeather()) ? layer : WeatherRadarLayer.OFF;
    }

    public static WeatherNetwork.Window snapshot() {
        var layer = visibleLayer();
        boolean fallout = showFallout();
        var view = layer == WeatherRadarLayer.OFF && !fallout ? null : WeatherClient.radarWindow(fallout || layer == WeatherRadarLayer.FLUX);
        if (view == null) {
            release();
            return null;
        }
        long now = System.nanoTime();
        if (fallout && view.fluxOnly() && layer != WeatherRadarLayer.FLUX) layer = WeatherRadarLayer.OFF;
        if (sampled == null || sampledLayer != layer || sampled.id() != view.id() || fallout != (readings != null)
                || fallout && (sampled.x() != view.x() || sampled.z() != view.z())
                || sampled.radius() != view.radius() || now >= nextRefresh) {
            refresh(view, layer, fallout);
            nextRefresh = now + REFRESH_NANOS;
        }
        return sampled;
    }

    public static int textureId() {
        return texture.getId();
    }

    private static void refresh(WeatherNetwork.Window view, WeatherRadarLayer layer, boolean fallout) {
        int radius = view.radius();
        int side = radius * 2 + 1;
        boolean flux = layer == WeatherRadarLayer.FLUX;
        int samplesPerChunk = fallout ? (radius <= 96 ? 8 : 4) : flux ? 2 : 1;
        int size = side * samplesPerChunk;
        if (texture == null || rasterSide != size || cells.length != side * side || fallout != (readings != null)) {
            release();
            cells = new int[side * side];
            if (fallout) readings = new int[side * side];
            rasterSide = size;
            texture = new DynamicTexture(size, size, false);
            Minecraft.getInstance().getTextureManager().register(LOCATION, texture);
        }
        if (layer != WeatherRadarLayer.OFF) WeatherClient.copyRadarCells(view, cells, flux);
        if (fallout) {
            route = WeatherClient.SURVEY.snapshot(readings, view.x(), view.z(), radius, view.surveyRank(), WeatherClient.seconds());
        }
        var image = texture.getPixels();
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                int column = x / samplesPerChunk;
                int row = z / samplesPerChunk;
                int index = row * side + column;
                int color = layer == WeatherRadarLayer.OFF ? 0 : flux ? fluxPixel(cells, side,
                        (x + .5f) / samplesPerChunk, (z + .5f) / samplesPerChunk, radius, view.localFlux())
                        : pixel(layer, cells[index], column - radius, row - radius, radius);
                if (fallout) {
                    color = FalloutSurvey.overlay(readings[index], x % samplesPerChunk, z % samplesPerChunk, samplesPerChunk, color);
                }
                image.setPixelRGBA(x, z, color);
            }
        }
        texture.upload();
        texture.setFilter(true, false);
        sampled = view;
        sampledLayer = layer;
    }

    static int pixel(WeatherRadarLayer layer, int cell, int dx, int dz, int radius) {
        if (!WeatherCellEncoding.valid(cell)) return 0;
        float intensity;
        int color;
        switch (layer) {
            case HUMIDITY -> {
                float humidity = WeatherCellEncoding.humidity(cell);
                intensity = 0.30f + 0.70f * humidity;
                color = gradient(0xb07a43, 0x45eadf, humidity);
            }
            case PRESSURE -> {
                float pressure = WeatherCellEncoding.pressure(cell);
                intensity = 0.45f + 0.55f * Math.abs(pressure * 2 - 1);
                color = gradient(0x8957fa, 0xffc050, pressure);
            }
            case WIND -> {
                float x = WeatherCellEncoding.windX(cell);
                float z = WeatherCellEncoding.windZ(cell);
                intensity = Math.min(1, Mth.sqrt(x * x + z * z));
                // Hue proceeds clockwise from east through south, west and north.
                float hue = (float) (Mth.atan2(z, x) / (2 * Math.PI) + 1) % 1;
                color = Mth.hsvToRgb(hue, 0.75f, 1);
            }
            case HABOOB -> {
                intensity = WeatherCellEncoding.haboob(cell);
                color = gradient(0xbf8050, 0xffc57c, intensity);
            }
            case PRECIPITATION -> {
                intensity = WeatherCellEncoding.precipitation(cell);
                color = gradient(0x44bdeb, 0xff8156, intensity);
            }
            default -> throw new AssertionError(layer);
        }
        return radarColor(color, intensity, dx, dz, radius);
    }

    static int fluxPixel(int[] cells, int side, float x, float z, int radius, boolean localFlux) {
        float intensity;
        int west = Mth.floor(x - .5f);
        int north = Mth.floor(z - .5f);
        if (localFlux) {
            // Older servers send sources with a short, wind-shaped fringe.
            intensity = 0f;
            for (int row = Math.max(0, north); row <= north + 1 && row < side; row++) {
                for (int column = Math.max(0, west); column <= west + 1 && column < side; column++) {
                    intensity = Math.max(intensity, FluxVisual.sample(cells[row * side + column],
                            (x - column - .5f) * 16f, (z - row - .5f) * 16f));
                }
            }
        } else {
            // The server already spread the plume. Interpolate the same chunk centers used by the shader atlas.
            float tx = x - west - .5f;
            float tz = z - north - .5f;
            int left = Math.max(0, west);
            int right = Math.min(side - 1, west + 1);
            int top = Math.max(0, north) * side;
            int bottom = Math.min(side - 1, north + 1) * side;
            intensity = Mth.lerp(tz,
                    Mth.lerp(tx, cells[top + left] & 255, cells[top + right] & 255),
                    Mth.lerp(tx, cells[bottom + left] & 255, cells[bottom + right] & 255)) / 255f;
        }
        if (intensity == 0f) return 0;
        return radarColor(gradient(0x68288f, 0xca58f4, intensity), (float) Math.sqrt(intensity),
                x - radius - .5f, z - radius - .5f, radius);
    }

    private static int radarColor(int color, float intensity, float dx, float dz, int radius) {
        float limit = radius;
        float inner = limit - Math.max(2.5f, limit * 0.20f);
        float distance = Mth.sqrt(dx * dx + dz * dz);
        float feather = Mth.clamp((limit - distance) / (limit - inner), 0, 1);
        feather *= feather * (3 - 2 * feather);
        int alpha = Math.round(MAX_ALPHA * intensity * feather);
        return (alpha << 24) | ((color & 255) << 16) | (color & 0xff00) | (color >>> 16);
    }

    private static int gradient(int from, int to, float amount) {
        int red = (int) Mth.lerp(amount, from >>> 16, to >>> 16);
        int green = (int) Mth.lerp(amount, from >>> 8 & 255, to >>> 8 & 255);
        int blue = (int) Mth.lerp(amount, from & 255, to & 255);
        return (red << 16) | (green << 8) | blue;
    }

    static void release() {
        if (texture != null) {
            Minecraft.getInstance().getTextureManager().release(LOCATION);
            texture = null;
        }
        cells = null;
        readings = null;
        route = FalloutSurvey.Route.NONE;
        sampled = null;
    }
}
