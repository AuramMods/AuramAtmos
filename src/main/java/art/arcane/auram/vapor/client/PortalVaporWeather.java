package art.arcane.auram.vapor.client;

import art.arcane.auram.field.PortalFieldNetwork.Region;
import art.arcane.auram.field.PortalFieldNetwork.VaporRoof;
import art.arcane.auram.field.PortalFieldNetwork.WeatherFrame;
import art.arcane.auram.field.PortalFieldNetwork.WeatherRegion;
import art.arcane.auram.field.VoxelGrid;
import art.arcane.auram.field.VoxelGrid.Position;
import art.arcane.auram.weather.WeatherCellEncoding;
import art.arcane.auram.weather.client.PortalWeatherClient;
import net.minecraft.core.SectionPos;

import java.util.Arrays;

/** Samples a destination's weather once per changed snapshot for the shared Vapor solver. */
final class PortalVaporWeather {
    private static final int SIDE = VoxelGrid.PORTAL_VAPOR.side();
    private static final int ROOF_SIDE = VaporWeatherWind.roofSide(SIDE);
    private static final int WIND_SIDE = VaporWeatherWind.windSide(ROOF_SIDE);
    private final Region region;
    private final Position origin;
    private final WeatherRegion column;
    private final String dimension;
    private VaporRoof receivedRoof;
    private VaporWeatherWind.Roof roof;
    private WeatherFrame receivedWeather;
    private VaporAtmosphere model;
    private long dayTime;
    private float rain;
    private VaporVolume.Erosion erosion = VaporVolume.Erosion.CLEAR;
    private VaporWeatherWind wind = VaporWeatherWind.CALM;

    PortalVaporWeather(Region region) {
        this.region = region;
        this.origin = region.vaporOrigin();
        this.column = new WeatherRegion(region.dimension(), SectionPos.x(region.section()), SectionPos.z(region.section()));
        this.dimension = region.dimension().toString();
    }

    void update(long time, float rainAtExit) {
        var nextRoof = PortalVaporSources.roof(region);
        var weather = PortalWeatherClient.weather(column);
        boolean roofChanged = nextRoof != receivedRoof;
        if (roofChanged) {
            receivedRoof = nextRoof;
            roof = nextRoof == null ? null : expandedRoof(nextRoof);
        }
        boolean weatherChanged = weather != receivedWeather;
        if (roofChanged || weatherChanged) {
            wind = roof == null || weather == null ? VaporWeatherWind.CALM : sampleWind(weather);
        }
        var atmosphere = VaporAtmosphere.current();
        if (atmosphere != model || roofChanged || weatherChanged || time != dayTime || rainAtExit != rain) {
            model = atmosphere;
            dayTime = time;
            rain = rainAtExit;
            erosion = atmosphere == null ? VaporVolume.Erosion.CLEAR : sampleErosion(atmosphere, weather);
        }
        receivedWeather = weather;
    }

    private VaporWeatherWind.Roof expandedRoof(VaporRoof incoming) {
        int[] heights = new int[ROOF_SIDE * ROOF_SIDE];
        Arrays.fill(heights, Integer.MAX_VALUE);
        for (int z = 0; z < SIDE; z++) {
            for (int x = 0; x < SIDE; x++) {
                short height = incoming.heights()[z * SIDE + x];
                if (height != VaporRoof.UNKNOWN) heights[z * ROOF_SIDE + x] = height;
            }
        }
        return new VaporWeatherWind.Roof(origin.x(), origin.z(), ROOF_SIDE, heights);
    }

    private VaporWeatherWind sampleWind(WeatherFrame weather) {
        float[] vectors = new float[2 * WIND_SIDE * WIND_SIDE];
        int startX = (origin.x() >> 4) - 1;
        int startZ = (origin.z() >> 4) - 1;
        for (int z = 0; z < WIND_SIDE; z++) {
            for (int x = 0; x < WIND_SIDE; x++) {
                int cell = weather.cell(startX + x, startZ + z);
                if (!WeatherCellEncoding.valid(cell)) continue;
                int index = 2 * (x + WIND_SIDE * z);
                vectors[index] = WeatherCellEncoding.windX(cell);
                vectors[index + 1] = WeatherCellEncoding.windZ(cell);
            }
        }
        if (roof == wind.roof() && Arrays.equals(vectors, wind.vectors())) return wind;
        return new VaporWeatherWind(roof, vectors);
    }

    private VaporVolume.Erosion sampleErosion(VaporAtmosphere atmosphere, WeatherFrame weather) {
        var ambient = atmosphere.sample(dimension, dayTime, 1.0f);
        if (ambient.clear()) return VaporVolume.Erosion.CLEAR;
        return VaporVolume.Erosion.sample(SIDE, (x, y, z) -> {
            int worldX = origin.x() + x;
            int worldY = origin.y() + y;
            int worldZ = origin.z() + z;
            float lingering = atmosphere.lingering(ambient, worldX, worldY, worldZ, false);
            if (roof == null || worldY < roof.firstExposedY()[z * ROOF_SIDE + x]) return lingering;
            int cell = weather == null ? 0 : weather.cell(worldX >> 4, worldZ >> 4);
            float precipitation = weather == null || weather.dust() || !WeatherCellEncoding.valid(cell)
                    ? rain : WeatherCellEncoding.precipitation(cell);
            return Math.min(1.0f, lingering + ambient.rain() * precipitation);
        });
    }

    VaporWeatherWind wind() {
        return wind;
    }

    VaporVolume.Erosion erosion() {
        return erosion;
    }
}
