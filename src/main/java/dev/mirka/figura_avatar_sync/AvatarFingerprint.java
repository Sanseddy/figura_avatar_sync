package dev.mirka.figura_avatar_sync;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/** Canonical, key-sorted SHA-256 of avatar NBT (CompoundTag iteration order is not deterministic). */
final class AvatarFingerprint {
    private static final int MAX_DEPTH = 256;

    private AvatarFingerprint() {
    }

    static String sha256(CompoundTag tag) {
        if (tag == null) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            hashTag(digest, tag, 0);
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException | RuntimeException | StackOverflowError e) {
            return null;
        }
    }

    private static void hashTag(MessageDigest digest, Tag tag, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("NBT too deep");
        if (tag == null || tag.getId() == Tag.TAG_END) {
            digest.update((byte) Tag.TAG_END);
            return;
        }
        digest.update(tag.getId());
        switch (tag.getId()) {
            case Tag.TAG_BYTE -> digest.update(((NumericTag) tag).getAsByte());
            case Tag.TAG_SHORT -> writeShort(digest, ((NumericTag) tag).getAsShort());
            case Tag.TAG_INT -> writeInt(digest, ((NumericTag) tag).getAsInt());
            case Tag.TAG_LONG -> writeLong(digest, ((NumericTag) tag).getAsLong());
            case Tag.TAG_FLOAT -> writeInt(digest, Float.floatToRawIntBits(((NumericTag) tag).getAsFloat()));
            case Tag.TAG_DOUBLE -> writeLong(digest, Double.doubleToRawLongBits(((NumericTag) tag).getAsDouble()));
            case Tag.TAG_BYTE_ARRAY -> {
                byte[] value = ((ByteArrayTag) tag).getAsByteArray();
                writeInt(digest, value.length);
                digest.update(value);
            }
            case Tag.TAG_STRING -> {
                byte[] value = ((StringTag) tag).getAsString().getBytes(StandardCharsets.UTF_8);
                writeInt(digest, value.length);
                digest.update(value);
            }
            case Tag.TAG_LIST -> {
                ListTag list = (ListTag) tag;
                writeInt(digest, list.size());
                for (int i = 0; i < list.size(); i++) hashTag(digest, list.get(i), depth + 1);
            }
            case Tag.TAG_COMPOUND -> {
                CompoundTag compound = (CompoundTag) tag;
                List<String> keys = new ArrayList<>(compound.getAllKeys());
                Collections.sort(keys);
                writeInt(digest, keys.size());
                for (String key : keys) {
                    byte[] name = key.getBytes(StandardCharsets.UTF_8);
                    writeInt(digest, name.length);
                    digest.update(name);
                    hashTag(digest, compound.get(key), depth + 1);
                }
            }
            case Tag.TAG_INT_ARRAY -> {
                int[] value = ((IntArrayTag) tag).getAsIntArray();
                writeInt(digest, value.length);
                for (int entry : value) writeInt(digest, entry);
            }
            case Tag.TAG_LONG_ARRAY -> {
                long[] value = ((LongArrayTag) tag).getAsLongArray();
                writeInt(digest, value.length);
                for (long entry : value) writeLong(digest, entry);
            }
            default -> throw new IllegalArgumentException("Unsupported NBT tag " + tag.getId());
        }
    }

    private static void writeShort(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 8));
        digest.update((byte) value);
    }

    private static void writeInt(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 24));
        digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8));
        digest.update((byte) value);
    }

    private static void writeLong(MessageDigest digest, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) digest.update((byte) (value >>> shift));
    }
}
