package art.arcane.auram.weather.client;

import org.junit.Test;

import javax.sound.sampled.AudioFormat;
import java.nio.ShortBuffer;

import static org.junit.Assert.*;

public final class RainPlaybackTest {
    @Test
    public void airborneLoopSkipsTheQuietEndsAndKeepsStereoAligned() throws Exception {
        var format = new AudioFormat(1000, 16, 2, true, false);
        short[] original = new short[4000];
        for (int frame = 250; frame < 1750; frame++) {
            original[2 * frame] = 1000;
            original[2 * frame + 1] = -2000;
        }
        try (var rain = new RainLoopStream(format, ShortBuffer.wrap(original), 0.9)) {
            for (int block = 0; block < 5; block++) {
                var samples = rain.read(4000).asShortBuffer();
                assertEquals(2000, samples.remaining());
                while (samples.hasRemaining()) {
                    assertEquals(1000, samples.get());
                    assertEquals(-2000, samples.get());
                }
            }
        }
    }
}
