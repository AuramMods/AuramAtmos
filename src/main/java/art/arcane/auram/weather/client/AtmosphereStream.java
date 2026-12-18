package art.arcane.auram.weather.client;

import net.minecraft.client.sounds.AudioStream;
import org.lwjgl.BufferUtils;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import static org.lwjgl.stb.STBVorbis.*;

public final class AtmosphereStream implements AudioStream {
    private final AtmosphereInput source;
    private final AudioFormat format;
    private final int inputChannels;
    private final boolean loop;
    private final AtmosphereSound sound;
    private long decoder;
    private ByteBuffer pcm;
    private FloatBuffer decoded;

    static AtmosphereStream open(InputStream input, AtmosphereSound sound, boolean mono, boolean loop,
                                 double offset) throws IOException {
        var source = new AtmosphereInput();
        long decoder = 0;
        try (var stack = MemoryStack.stackPush()) {
            source.read(input);
            var error = stack.mallocInt(1);
            decoder = source.openDecoder(error);
            if (decoder == 0) throw new IOException("Vorbis open failed: " + error.get(0));
            var info = stb_vorbis_get_info(decoder, STBVorbisInfo.malloc(stack));
            int start = loop ? (int) (stb_vorbis_stream_length_in_samples(decoder) * offset) : 0;
            if (start > 0 && !stb_vorbis_seek(decoder, start) && !stb_vorbis_seek_start(decoder)) {
                throw new IOException("Could not seek in Vorbis stream");
            }
            int inputChannels = info.channels();
            if (inputChannels != 1 && inputChannels != 2) {
                throw new IOException("Expected a mono or stereo Vorbis stream, found " + inputChannels + " channels");
            }
            int channels = mono ? 1 : inputChannels;
            var format = new AudioFormat(info.sample_rate(), 16, channels, true, false);
            return new AtmosphereStream(source, decoder, format, inputChannels, loop, sound);
        } catch (IOException | RuntimeException | Error exception) {
            if (decoder != 0) stb_vorbis_close(decoder);
            try {
                source.close();
            } catch (IOException cleanup) {
                exception.addSuppressed(cleanup);
            }
            throw exception;
        }
    }

    private AtmosphereStream(AtmosphereInput source, long decoder, AudioFormat format, int inputChannels, boolean loop,
                             AtmosphereSound sound) {
        this.source = source;
        this.decoder = decoder;
        this.format = format;
        this.inputChannels = inputChannels;
        this.loop = loop;
        this.sound = sound;
    }

    AtmosphereMix.Acoustics acoustics() {
        return sound.acoustics();
    }

    public void startFade() {
        sound.startFade();
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    @Override
    public synchronized ByteBuffer read(int size) {
        if (decoder == 0) return null;
        if (pcm == null || pcm.capacity() < size) pcm = BufferUtils.createByteBuffer(size);
        pcm.clear().limit(size);
        int channels = format.getChannels();
        int frameSize = format.getFrameSize();
        var samples = pcm.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        int capacity = size / frameSize * inputChannels;
        if (decoded == null || decoded.capacity() < capacity) decoded = BufferUtils.createFloatBuffer(capacity);
        int frames = 0;
        while (samples.remaining() >= channels) {
            int read = decode(samples, channels);
            frames += read;
            if (samples.remaining() < channels || !loop) break;
            if (read == 0) {
                if (!stb_vorbis_seek_start(decoder)) break;
                read = decode(samples, channels);
                if (read == 0) break;
                frames += read;
            }
        }
        return frames == 0 ? null : pcm.limit(frames * frameSize);
    }

    private int decode(ShortBuffer output, int channels) {
        decoded.clear().limit(output.remaining() / channels * inputChannels);
        int frames = stb_vorbis_get_samples_float_interleaved(decoder, inputChannels, decoded);
        // Use independent positions for decoded floats and the packed PCM destination.
        int start = output.position();
        int end = frames * inputChannels;
        if (channels == inputChannels) {
            for (int i = 0; i < end; i++) {
                output.put(start + i, quantize(decoded.get(i)));
            }
        } else {
            for (int i = 0; i < frames; i++) {
                float left = decoded.get(2 * i);
                float right = decoded.get(2 * i + 1);
                output.put(start + i, quantize((left + right) * 0.5f));
            }
        }
        output.position(start + frames * channels);
        return frames;
    }

    private static short quantize(float sample) {
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample * 32768f)));
    }

    @Override
    public synchronized void close() throws IOException {
        if (decoder == 0) return;
        stb_vorbis_close(decoder);
        decoder = 0;
        source.close();
    }
}
