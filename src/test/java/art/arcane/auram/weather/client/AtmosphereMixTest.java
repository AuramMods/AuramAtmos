package art.arcane.auram.weather.client;

import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import java.util.OptionalInt;

import static art.arcane.auram.weather.client.AtmosphereMix.*;
import static org.junit.Assert.*;

public final class AtmosphereMixTest {
    @Test
    public void thunderUsesHorizontalDistanceAndSpeedOfSound() {
        assertEquals(500d, distance(-300, -400, 0, 0), 0d);
        assertEquals(1_000_000_000L, planThunder(343d).travelNanos());
        assertEquals(2_915_451_895L, planThunder(1000d).travelNanos());
        assertTrue(planThunder(359.999d).close());
        assertFalse(planThunder(360d).close());
        assertNull(planThunder(1000.001d));
    }

    @Test
    public void distantThunderIsQuieterDullerAndWetter() {
        var near = thunder(300, 0f, 0, 1f, false);
        var far = thunder(1000, 0f, 0, 1f, true);
        assertTrue(far.gain() < near.gain());
        assertTrue(far.acoustics().highFrequencies() < near.acoustics().highFrequencies());
        assertTrue(far.acoustics().reverb() > near.acoustics().reverb());
        var deepest = thunder(1000, 1f, 50, 1f, true);
        assertTrue(deepest.gain() > 0f && deepest.gain() < far.gain());
        assertTrue(deepest.acoustics().highFrequencies() < far.acoustics().highFrequencies());
        assertEquals(Voice.SILENT, thunder(1000, 1f, 50.01d, 1f, true));
    }

    @Test
    public void distantRecordingsGainTwentyPercentWithoutChangingAcoustics() {
        for (double distance : new double[]{500d, 750d, 1000d}) {
            var close = thunder(distance, 0f, 0d, 1f, false);
            var distant = thunder(distance, 0f, 0d, 1f, true);
            assertEquals(close.gain() * 1.2f, distant.gain(), 0.00001f);
            assertEquals(close.acoustics(), distant.acoustics());
        }
    }

    @Test
    public void thunderPansAt24BlocksWithoutChangingItsBearingOrDistanceMix() {
        var listener = new Vec3(250, 96, -560);
        var playback = thunderPanPosition(-50, -960, listener);
        assertEquals(24, distance(playback.x, playback.z, listener.x, listener.z), 0.000001d);
        assertEquals(-14.4d, playback.x - listener.x, 0.000001d);
        assertEquals(-19.2d, playback.z - listener.z, 0.000001d);
        assertEquals(listener.y, playback.y, 0d);
        assertEquals(500, distance(-50, -960, listener.x, listener.z), 0d);
        assertEquals(new Vec3(240, 96, -560), thunderPanPosition(240, -560, listener));
        assertEquals(listener, thunderPanPosition(250, -560, listener));
    }

    @Test
    public void rainStartsSubtleAndCrossfadesAboveHalfIntensity() {
        var ground = uniformShelter(0);
        assertEquals(RainMix.SILENT, rain(0.2f, ground, false));
        var subtle = rain(0.5f, ground, false);
        var blend = rain(0.525f, ground, false);
        var heavy = rain(0.55f, ground, false);
        assertTrue(subtle.subtle().gain() > 0f);
        assertEquals(0f, subtle.heavy().gain(), 0f);
        assertTrue(blend.subtle().gain() > 0f && blend.heavy().gain() > 0f);
        assertEquals(0f, heavy.subtle().gain(), 0f);
        assertTrue(heavy.heavy().gain() > 0f);
        assertEquals(RainMix.SILENT, rain(1f, uniformShelter(50), true));
    }

    @Test
    public void rainThresholdNoiseDoesNotPulseAtAFixedPosition() {
        var ground = uniformShelter(0);
        for (float threshold : new float[]{0.2f, 0.5f}) {
            var below = rain(threshold - 0.001f, ground, false);
            var above = rain(threshold + 0.001f, ground, false);
            assertEquals("Rain gain jumped across " + threshold, below.subtle().gain() + below.heavy().gain(),
                    above.subtle().gain() + above.heavy().gain(), 0.01f);
        }
    }

    @Test
    public void roofsUseOnlyTheIndoorRecordingAndRainDiesOutAtSevenBlocks() {
        var outdoors = rain(0.9f, uniformShelter(0), false);
        var shallow = rain(0.9f, uniformShelter(-4), false);
        var deep = rain(0.9f, uniformShelter(-6), false);
        assertEquals(0f, outdoors.inside().gain(), 0f);
        assertEquals(0f, shallow.heavy().gain(), 0f);
        assertEquals(Voice.SILENT, shallow.airborne());
        assertTrue(shallow.inside().gain() > 0f);
        assertTrue(deep.inside().gain() > 0f && deep.inside().gain() < shallow.inside().gain());
        assertSilent(rain(0.9f, uniformShelter(-7), false));
        assertSilent(rain(0.9f, uniformShelter(-20), false));
        assertTrue(rain(0.3f, uniformShelter(-4), false).inside().gain() > 0f);
    }

    @Test
    public void heavyRainCrossfadesFromGroundToVanillaBetweenFiveAndEightBlocks() {
        var ground = rain(0.75f, uniformShelter(5), false);
        var middle = rain(0.75f, uniformShelter(6.5), false);
        var airborne = rain(0.75f, uniformShelter(8), false);
        assertEquals(Voice.SILENT, ground.airborne());
        assertEquals(ground.heavy().gain() * 0.5f, middle.heavy().gain(), 0.00001f);
        assertEquals(airborne.airborne().gain() * 0.5f, middle.airborne().gain(), 0.00001f);
        assertEquals(0f, airborne.heavy().gain(), 0f);
        assertEquals(0.2f, airborne.airborne().gain(), 0.00001f);
        assertEquals(0.1f, rain(0.525f, uniformShelter(8), false).airborne().gain(), 0.00001f);
    }

    @Test
    public void subtleRainFadesOutWithoutEverHandingOffToVanilla() {
        var ground = rain(0.5f, uniformShelter(3), false);
        var middle = rain(0.5f, uniformShelter(4), false);
        assertEquals(ground.subtle().gain() * 0.5f, middle.subtle().gain(), 0.00001f);
        assertEquals(Voice.SILENT, middle.airborne());
        assertSilent(rain(0.5f, uniformShelter(5), false));
        assertSilent(rain(0.5f, uniformShelter(40), false));
    }

    @Test
    public void heavyRainTrackIsHalvedWithoutTurningDownTheIndoorRecording() {
        assertEquals(0.32f, rain(0.75f, uniformShelter(0), false).heavy().gain(), 0.00001f);
        var indoors = rain(0.75f, uniformShelter(-3), false);
        assertEquals(0f, indoors.heavy().gain(), 0f);
        assertEquals(0.608f, indoors.inside().gain(), 0.00001f);
        assertEquals(0.41f, rain(0.5f, uniformShelter(0), false).subtle().gain(), 0.00001f);
    }

    @Test
    public void crossingARoofEdgeMixesBothRecordingsWithOppositeFilterCurves() {
        WeatherShelter.SurfaceHeight roof = (columnX, columnZ) -> OptionalInt.of(columnX >= 0 ? 67 : 64);
        var outside = rain(0.8f, WeatherShelter.sample(-1d, 0.5d, 64, 65.62, roof), false);
        var edge = rain(0.8f, WeatherShelter.sample(0d, 0.5d, 64, 65.62, roof), false);
        var inside = rain(0.8f, WeatherShelter.sample(1d, 0.5d, 64, 65.62, roof), false);
        assertTrue(edge.heavy().gain() > 0f && edge.inside().gain() > 0f);
        assertTrue(edge.heavy().gain() < outside.heavy().gain());
        assertTrue(inside.inside().gain() > edge.inside().gain());
        assertTrue(inside.heavy().acoustics().highFrequencies() < edge.heavy().acoustics().highFrequencies());
        assertTrue(inside.inside().acoustics().highFrequencies() > edge.inside().acoustics().highFrequencies());
    }

    @Test
    public void filterChangesEaseTowardTheirNewSettingsAndThenSettle() {
        var target = new Acoustics(0.18f, 0.29f);
        var next = Acoustics.CLEAR.approach(target, 0.12f);
        assertTrue(target.highFrequencies() < next.highFrequencies() && next.highFrequencies() < 1f);
        assertTrue(0f < next.reverb() && next.reverb() < target.reverb());
        for (int tick = 0; tick < 100; tick++) next = next.approach(target, 0.12f);
        assertEquals(target, next);
    }

    @Test
    public void eachStormBedHasQuarterGainAndIsMuffledUnderCover() {
        var outdoors = stormBed(0f, 0, 1f);
        var indoors = stormBed(1f, 5, 1f);
        var edge = stormBed(0.5f, 5, 1f);
        assertEquals(0.25f, outdoors.gain(), 0f);
        assertTrue(indoors.gain() < outdoors.gain());
        assertTrue(indoors.acoustics().highFrequencies() < outdoors.acoustics().highFrequencies());
        assertTrue(edge.gain() < outdoors.gain() && edge.gain() > indoors.gain());
    }

    @Test
    public void heavyWindRequiresPeakAtumDustAndSnowWindRequiresAltitudeAndWind() {
        var peak = wind(true, 1f, 0.9f, 0f, 64, 0f, 0d);
        assertEquals(Wind.HIGH, peak.track());
        assertEquals(0.5f, peak.voice().gain(), 0f);
        assertEquals(Wind.MEDIUM, wind(true, 1f, 0.85f, 0f, 64, 0f, 0d).track());
        assertEquals(Wind.MEDIUM, wind(false, 1f, 0.9f, 0f, 64, 0f, 0d).track());
        assertEquals(Wind.SNOW, wind(false, 0.5f, 0f, 0.3f, 115, 0f, 0d).track());
        assertEquals(Wind.MEDIUM, wind(false, 0.5f, 0f, 0.3f, 114, 0f, 0d).track());
        assertEquals(0f, wind(false, 0.2f, 0f, 0f, 64, 0f, 0d).voice().gain(), 0f);
    }

    private static WeatherShelter uniformShelter(double heightAboveSurface) {
        double feet = 64d + heightAboveSurface;
        return WeatherShelter.sample(0.5d, 0.5d, feet, feet + 1.62d,
                (columnX, columnZ) -> OptionalInt.of(64));
    }

    private static void assertSilent(RainMix mix) {
        assertEquals(0f, mix.subtle().gain(), 0f);
        assertEquals(0f, mix.heavy().gain(), 0f);
        assertEquals(0f, mix.inside().gain(), 0f);
        assertEquals(0f, mix.airborne().gain(), 0f);
    }
}
