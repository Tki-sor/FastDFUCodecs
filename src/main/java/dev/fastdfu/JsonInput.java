package dev.fastdfu;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static java.nio.charset.CodingErrorAction.REPLACE;

/** Input for the audited, synchronous Gson readers only. Owns exactly one resource stream. */
public final class JsonInput implements ReadableByteChannel {
    private InputStream stream;

    private JsonInput(InputStream input) {
        stream = Objects.requireNonNull(input);
    }

    /** The JDK decoder still handles malformed and split sequences just as InputStreamReader does. */
    public static BufferedReader open(InputStream input) {
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(REPLACE).onUnmappableCharacter(REPLACE);
        var reader = new BufferedReader(Channels.newReader(new JsonInput(input), decoder, 1024), 256);
        Stats.JSON_COMPACT.hit();
        return reader;
    }

    @Override public int read(ByteBuffer dst) throws IOException {
        InputStream in = stream;
        if (in == null) throw new ClosedChannelException();
        int left = dst.remaining();
        if (left == 0) return 0;
        int count;
        if (dst.hasArray()) {
            int at = dst.position();
            count = in.read(dst.array(), dst.arrayOffset() + at, left);
            if (count > 0) dst.position(at + count);
        } else {
            // Other JDK implementations may use a direct buffer.
            if (dst.isReadOnly()) throw new IllegalArgumentException("read-only buffer");
            byte[] bytes = new byte[Math.min(left, 1024)];
            count = in.read(bytes);
            if (count > 0) dst.put(bytes, 0, count);
        }
        if (count == 0) throw new IOException("Underlying input stream returned zero bytes");
        return count;
    }

    @Override public boolean isOpen() { return stream != null; }

    @Override public void close() throws IOException {
        InputStream in = stream;
        stream = null;
        if (in != null) in.close();
    }
}
