package dev.mirka.figura_avatar_sync;

import java.util.Objects;

/** One ordered transfer, fixed capacity, only complete transfers are published. */
final class Assembly {
    static final long TIMEOUT_NANOS = 10_000_000_000L;
    final byte[] data;
    final long expires;
    int offset;

    Assembly(int size) {
        this(size, TIMEOUT_NANOS);
    }

    Assembly(int size, long timeoutNanos) {
        if (size < 1 || size > Wire.MAX_AVATAR) throw new IllegalArgumentException("Invalid avatar size");
        if (timeoutNanos < 1) throw new IllegalArgumentException("Invalid timeout");
        data = new byte[size];
        expires = System.nanoTime() + timeoutNanos;
    }

    boolean append(int position, byte[] chunk) {
        return append(position, chunk, System.nanoTime());
    }

    boolean append(int position, byte[] chunk, long now) {
        Objects.requireNonNull(chunk);
        if (position != offset || now >= expires || chunk.length == 0
                || chunk.length > Wire.CHUNK || chunk.length != Math.min(Wire.CHUNK, data.length - offset)) {
            return false;
        }
        System.arraycopy(chunk, 0, data, offset, chunk.length);
        offset += chunk.length;
        return true;
    }

    boolean complete() { return offset == data.length; }
    boolean expired(long now) { return now >= expires; }
    int remaining() { return data.length - offset; }
}
