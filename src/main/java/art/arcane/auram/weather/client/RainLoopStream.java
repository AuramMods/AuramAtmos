package art.arcane.auram.weather.client;

import com.mojang.blaze3d.audio.OggAudioStream;
import net.minecraft.client.sounds.AudioStream;
import org.lwjgl.BufferUtils;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ShortBuffer;

final class RainLoopStream implements AudioStream {
    private final AudioFormat format;
    private final short[] loop;
    private int cursor;
    private ByteBuffer output;

    static RainLoopStream open(InputStream input, double offset) throws IOException {
        try (var source = new OggAudioStream(input)) {
            var format = source.getFormat();
            int bytes = (int) (format.getSampleRate() * format.getFrameSize() * 4);
            return new RainLoopStream(format, source.read(bytes).asShortBuffer(), offset);
        }
    }

    RainLoopStream(AudioFormat format, ShortBuffer sample, double offset) throws IOException {
        this.format = format;
        int channels = format.getChannels();
        int frames = sample.remaining() / channels;
        if (frames == 0) throw new IOException("Empty vanilla rain recording");
        // Vanilla rain is a one-shot with a quiet attack and tail. Loop its steady portion.
        int trim = Math.min(Math.round(format.getSampleRate() * 0.25f), frames / 4);
        int end = frames - trim;
        int overlap = Math.min(Math.round(format.getSampleRate() * 0.05f), (end - trim) / 4);
        int start = trim + overlap;
        loop = new short[(end - start) * channels];
        var body = sample.slice();
        body.get(start * channels, loop, 0, loop.length);
        for (int frame = 0; frame < overlap; frame++) {
            float blend = (frame + 1f) / overlap;
            int tail = loop.length - (overlap - frame) * channels;
            int head = (trim + frame) * channels;
            for (int channel = 0; channel < channels; channel++) {
                short before = loop[tail + channel];
                short after = body.get(head + channel);
                loop[tail + channel] = (short) Math.round(before + (after - before) * blend);
            }
        }
        cursor = (int) ((end - start) * offset) * channels;
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    @Override
    public ByteBuffer read(int size) {
        int alignedSize = size / format.getFrameSize() * format.getFrameSize();
        if (output == null || output.capacity() < alignedSize) output = BufferUtils.createByteBuffer(alignedSize);
        output.clear().limit(alignedSize);
        var samples = output.asShortBuffer();
        while (samples.hasRemaining()) {
            int count = Math.min(samples.remaining(), loop.length - cursor);
            samples.put(loop, cursor, count);
            cursor = (cursor + count) % loop.length;
        }
        return output;
    }

    @Override
    public void close() {}
}
