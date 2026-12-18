package art.arcane.auram.weather.client;

import org.lwjgl.system.MemoryUtil;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.lwjgl.stb.STBVorbis.stb_vorbis_open_filename;
import static org.lwjgl.stb.STBVorbis.stb_vorbis_open_memory;

/** Owns the compressed data until the Vorbis decoder closes. */
final class AtmosphereInput implements AutoCloseable {
    private static final int MAX_COMPRESSED_BYTES = 32 << 20;
    private ByteBuffer bytes;
    private Path file;

    void read(InputStream input) throws IOException {
        int initial = Math.max(64 << 10, Math.min(input.available(), MAX_COMPRESSED_BYTES));
        bytes = MemoryUtil.memAlloc(initial);
        var source = Channels.newChannel(input);
        while (source.read(bytes) >= 0) {
            if (bytes.hasRemaining()) continue;
            int next = input.read();
            if (next < 0) break;
            if (bytes.capacity() == MAX_COMPRESSED_BYTES) {
                // Resource packs can replace any recording with a longer one.
                file = Files.createTempFile("auram-atmosphere-", ".ogg");
                try (var target = FileChannel.open(file, StandardOpenOption.WRITE)) {
                    bytes.flip();
                    while (bytes.hasRemaining()) target.write(bytes);
                    var stream = Channels.newOutputStream(target);
                    stream.write(next);
                    input.transferTo(stream);
                }
                MemoryUtil.memFree(bytes);
                bytes = null;
                return;
            }
            bytes = MemoryUtil.memRealloc(bytes, Math.min(MAX_COMPRESSED_BYTES, 2 * bytes.capacity()));
            bytes.put((byte) next);
        }
        bytes.flip();
    }

    long openDecoder(IntBuffer error) {
        return bytes == null ? stb_vorbis_open_filename(file.toString(), error, null)
                : stb_vorbis_open_memory(bytes, error, null);
    }

    @Override public void close() throws IOException {
        if (bytes != null) {
            MemoryUtil.memFree(bytes);
            bytes = null;
        }
        if (file != null) Files.deleteIfExists(file);
    }
}
