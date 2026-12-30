package dev.mirka.figura_avatar_sync;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;
import net.minecraft.nbt.*;

/** Avatar NBT codec: uncompressed size is bounded first, then the payload travels gzip-compressed. */
final class AvatarBytes {
    static byte[] encode(CompoundTag avatar) throws IOException {
        var rawOut = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new FilterOutputStream(rawOut) {
            int remaining = Wire.MAX_AVATAR;
            private void reserve(int n) throws IOException {
                if (n > remaining) throw new IOException("Avatar exceeds the local 8 MiB limit");
                remaining -= n;
            }
            @Override public void write(int b) throws IOException { reserve(1); out.write(b); }
            @Override public void write(byte[] b, int pos, int n) throws IOException { reserve(n); out.write(b,pos,n); }
        })) { NbtIo.write(avatar, out); }
        var compressedOut = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressedOut)) {
            gzip.write(rawOut.toByteArray());
        }
        byte[] compressed = compressedOut.toByteArray();
        if (compressed.length > Wire.MAX_AVATAR) throw new IOException("Avatar exceeds the local 8 MiB limit");
        return compressed;
    }

    static boolean isCompressed(byte[] bytes) {
        return bytes != null && bytes.length >= 2 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b;
    }

    static CompoundTag decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > Wire.MAX_AVATAR) return null;
        try {
            byte[] raw = isCompressed(bytes) ? inflateBounded(bytes) : bytes;
            if (raw == null) return null;
            return decodeRaw(raw);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Strict single-member gzip inflate: rejects trailing bytes and verifies CRC/ISIZE. */
    private static byte[] inflateBounded(byte[] compressed) throws IOException {
        if (compressed.length < 18) throw new IOException("Truncated gzip avatar");
        int flags = compressed[3] & 0xff;
        int pos = 10;
        if ((flags & 0x04) != 0) { // FEXTRA
            if (pos + 2 > compressed.length) throw new IOException("Truncated gzip extra field");
            int xlen = (compressed[pos] & 0xff) | ((compressed[pos + 1] & 0xff) << 8);
            pos += 2 + xlen;
        }
        if ((flags & 0x08) != 0) pos = skipZeroTerminated(compressed, pos); // FNAME
        if ((flags & 0x10) != 0) pos = skipZeroTerminated(compressed, pos); // FCOMMENT
        if ((flags & 0x02) != 0) pos += 2; // FHCRC
        if (pos > compressed.length - 8) throw new IOException("Truncated gzip avatar");

        var out = new ByteArrayOutputStream();
        var inflater = new Inflater(true);
        try {
            inflater.setInput(compressed, pos, compressed.length - pos);
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int read;
                try {
                    read = inflater.inflate(buffer);
                } catch (DataFormatException e) {
                    throw new IOException("Invalid gzip avatar", e);
                }
                if (read == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) throw new IOException("Truncated gzip avatar");
                    continue;
                }
                if (out.size() + read > Wire.MAX_AVATAR) throw new IOException("Inflated avatar exceeds the local 8 MiB limit");
                out.write(buffer, 0, read);
            }
            long consumed = inflater.getBytesRead();
            if (consumed < 0 || consumed > compressed.length) throw new IOException("Invalid gzip avatar");
            int trailer = pos + (int) consumed;
            if (trailer + 8 != compressed.length) throw new IOException("Trailing bytes after gzip avatar");
            byte[] raw = out.toByteArray();
            var crc = new CRC32();
            crc.update(raw);
            var trailerBuf = ByteBuffer.wrap(compressed, trailer, 8).order(ByteOrder.LITTLE_ENDIAN);
            if (trailerBuf.getInt() != (int) crc.getValue()) throw new IOException("Gzip CRC mismatch");
            if ((trailerBuf.getInt() & 0xffffffffL) != (raw.length & 0xffffffffL)) throw new IOException("Gzip size mismatch");
            return raw;
        } finally {
            inflater.end();
        }
    }

    private static int skipZeroTerminated(byte[] data, int pos) throws IOException {
        while (pos < data.length) {
            if (data[pos++] == 0) return pos;
        }
        throw new IOException("Truncated gzip header field");
    }

    private static CompoundTag decodeRaw(byte[] bytes) throws IOException {
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            CompoundTag tag = NbtIo.read(in, NbtAccounter.create(Wire.MAX_AVATAR));
            if (tag == null || in.available() != 0 || !tag.contains("models", Tag.TAG_COMPOUND)) return null;
            if (tag.contains("textures") && !tag.contains("textures", Tag.TAG_COMPOUND)) return null;
            CompoundTag texturesRoot = tag.getCompound("textures");
            if (texturesRoot.contains("src") && !texturesRoot.contains("src", Tag.TAG_COMPOUND)) return null;
            CompoundTag textures = texturesRoot.getCompound("src");
            int pixels = 0;
            if (textures.size() > 256) return null;
            for (String key : textures.getAllKeys()) {
                if (!textures.contains(key, Tag.TAG_BYTE_ARRAY)) return null;
                byte[] png = textures.getByteArray(key);
                if (png.length < 24) return null;
                var header = java.nio.ByteBuffer.wrap(png);
                if (header.getLong() != 0x89504e470d0a1a0aL || header.getInt() != 13
                        || header.getInt() != 0x49484452) return null;
                int width = header.getInt(), height = header.getInt();
                if (width < 1 || height < 1 || width > 2048 || height > 2048) return null;
                pixels += width * height;
                if (pixels > 16_777_216) return null;
            }
            return tag;
        }
    }
}
