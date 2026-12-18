package art.arcane.auram.vapor.client;

import art.arcane.auram.field.VoxelGrid.Position;

import java.util.BitSet;
import java.util.function.Predicate;

import static art.arcane.auram.field.VoxelGrid.SECTION;
import static art.arcane.auram.vapor.client.VaporVolume.Erosion.SHIFT;
import static art.arcane.auram.vapor.client.VaporVolume.Erosion.SIDE_SAMPLES;
import static art.arcane.auram.vapor.client.VaporVolume.Erosion.sampleOffset;

/** Immutable atmosphere inputs. All live world reads finish before the worker sees the snapshot. */
final class VaporErosionSnapshot {
    interface ColumnHeight {
        int at(int x, int z);
    }

    interface Precipitation {
        boolean at(int x, int y, int z);
    }

    private final VaporAtmosphere atmosphere;
    private final VaporAtmosphere.Sample weather;
    private final Position origin;
    private final BitSet rainySamples;
    private final VaporPlanet planet;

    private VaporErosionSnapshot(VaporAtmosphere atmosphere, VaporAtmosphere.Sample weather,
                                 Position origin, BitSet rainySamples, VaporPlanet planet) {
        this.planet = planet;
        this.atmosphere = atmosphere;
        this.weather = weather;
        this.origin = origin;
        this.rainySamples = rainySamples;
    }

    static VaporErosionSnapshot capture(VaporAtmosphere atmosphere, VaporAtmosphere.Sample weather, Position origin,
                                        Predicate<Position> hasSection, ColumnHeight height, Precipitation precipitation) {
        return capture(atmosphere, weather, origin, null, hasSection, height, precipitation);
    }

    static VaporErosionSnapshot capture(VaporAtmosphere atmosphere, VaporAtmosphere.Sample weather, Position origin,
                                        VaporPlanet planet, Predicate<Position> hasSection, ColumnHeight height, Precipitation precipitation) {
        if (weather == null || weather.clear()) return null;
        BitSet rainySamples = weather.rain() > 0.0f
                ? (planet == null ? captureRain(origin, hasSection, height, precipitation)
                : capturePlanetRain(origin, planet, hasSection, height, precipitation)) : null;
        return new VaporErosionSnapshot(atmosphere, weather, origin, rainySamples, planet);
    }

    private static BitSet captureRain(Position origin, Predicate<Position> hasSection,
                                      ColumnHeight height, Precipitation precipitation) {
        var result = new BitSet(SIDE_SAMPLES * SIDE_SAMPLES * SIDE_SAMPLES);
        for (int z = 0; z < SIDE_SAMPLES; z++) {
            int worldZ = origin.z() + sampleOffset(z);
            int sectionZ = Math.floorDiv(worldZ, SECTION);
            for (int x = 0; x < SIDE_SAMPLES; x++) {
                int worldX = origin.x() + sampleOffset(x);
                int sectionX = Math.floorDiv(worldX, SECTION);
                int lastSectionY = Integer.MIN_VALUE;
                int lastBiomeY = Integer.MIN_VALUE;
                int surface = 0;
                boolean loaded = false;
                boolean hasSurface = false;
                boolean rainy = false;
                for (int y = 0; y < SIDE_SAMPLES; y++) {
                    int worldY = origin.y() + sampleOffset(y);
                    int sectionY = Math.floorDiv(worldY, SECTION);
                    if (sectionY != lastSectionY) {
                        loaded = hasSection.test(new Position(sectionX, sectionY, sectionZ));
                        lastSectionY = sectionY;
                    }
                    if (!loaded) continue;
                    if (!hasSurface) {
                        surface = height.at(worldX, worldZ);
                        hasSurface = true;
                    }
                    // Underground and covered cells retain the precipitation of the exact surface biome.
                    int biomeY = Math.max(worldY, surface);
                    if (biomeY != lastBiomeY) {
                        rainy = precipitation.at(worldX, biomeY, worldZ);
                        lastBiomeY = biomeY;
                    }
                    if (rainy) result.set(index(x, y, z));
                }
            }
        }
        return result;
    }

    private static BitSet capturePlanetRain(Position origin, VaporPlanet planet, Predicate<Position> hasSection,
                                             ColumnHeight height, Precipitation precipitation) {
        var result = new BitSet();
        for (int z = 0; z < SIDE_SAMPLES; z++) {
            for (int y = 0; y < SIDE_SAMPLES; y++) {
                for (int x = 0; x < SIDE_SAMPLES; x++) {
                    var pos = planet.storage(origin.x() + sampleOffset(x), origin.y() + sampleOffset(y), origin.z() + sampleOffset(z));
                    if (!hasSection.test(pos.section())) continue;
                    int surface = height.at(pos.x(), pos.z());
                    if (precipitation.at(pos.x(), Math.max(pos.y(), surface), pos.z())) result.set(index(x, y, z));
                }
            }
        }
        return result;
    }

    VaporVolume.Erosion resolve() {
        if (planet != null) return VaporVolume.Erosion.sample((x, y, z) -> {
            var pos = planet.storage(origin.x() + x, origin.y() + y, origin.z() + z);
            return atmosphere.lingering(weather, pos.x(), pos.y(), pos.z(),
                    rainySamples != null && rainySamples.get(index(x >> SHIFT, y >> SHIFT, z >> SHIFT)));
        });
        if (!atmosphere.variesHorizontally(weather)) {
            return VaporVolume.Erosion.layered(y -> atmosphere.lingering(weather, 0, origin.y() + y, 0, false),
                    y -> atmosphere.lingering(weather, 0, origin.y() + y, 0, true), rainySamples);
        }
        return VaporVolume.Erosion.sample((x, y, z) -> this.atmosphere.lingering(this.weather,
                this.origin.x() + x, this.origin.y() + y, this.origin.z() + z,
                this.rainySamples != null && this.rainySamples.get(index(x >> SHIFT, y >> SHIFT, z >> SHIFT))));
    }

    private static int index(int x, int y, int z) {
        return x + SIDE_SAMPLES * (y + SIDE_SAMPLES * z);
    }
}
