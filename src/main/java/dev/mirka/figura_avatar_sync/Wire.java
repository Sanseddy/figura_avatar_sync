package dev.mirka.figura_avatar_sync;

import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record Wire(int op, UUID owner, int value, byte[] bytes) implements CustomPacketPayload {
    static final UUID NONE = new UUID(0, 0);
    static final byte[] EMPTY = {};
    static final int CHUNK = 24000, MAX_AVATAR = 8 * 1024 * 1024, MAX_PING = 1024;
    /** Global limit for all raw avatar bytes kept in server/client relay memory (published + staging). */
    static final int MAX_TOTAL_BYTES = 96 * 1024 * 1024;
    /** Maximum number of incomplete uploads/transfers kept at once. */
    static final int MAX_PENDING_UPLOADS = 4;

    static final int HELLO = 0, READY = 1, BEGIN = 2, CHUNK_DATA = 3, REMOVE = 4, PING = 5, SYNC_PING = 6,
            OFF = 7, PUBLISHED = 8, FAILED = 9, ADMIN_REQUEST = 10, ADMIN_LIST = 11,
            ADMIN_REMOVE = 12, ADMIN_DELETE = 13, ADMIN_END = 14, RELOAD_REQUEST = 15, ADMIN_RESEND = 16,
            ADMIN_BLOCK = 17, ADMIN_RESEND_ALL = 18, ADMIN_CLEAR_ALL = 19, BLOCK_STATE = 20,
            ADMIN_PREVIEW = 21, PREVIEW_BEGIN = 22, PREVIEW_CHUNK = 23;

    static boolean blockedAction(int op) {
        return op == BEGIN || op == CHUNK_DATA || op == PING || op == SYNC_PING
                || op == REMOVE || op == RELOAD_REQUEST;
    }

    /** READY.value: which relay mode the server negotiated. */
    static final int MODE_SESSION = 5;
    /** READY.value bit: the receiving player may manage stored avatars from the Figura interface. */
    static final int MODE_ADMIN = 8;
    /** FAILED.value: coarse reason shown to the client. */
    static final int FAIL_FORMAT = 1, FAIL_RATE = 2, FAIL_SIZE = 3, FAIL_PENDING = 4,
            FAIL_MEMORY = 5, FAIL_STATE = 6, FAIL_TIMEOUT = 7;

    static final Type<Wire> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(LocalRelay.MOD_ID, "avatar"));
    static final StreamCodec<RegistryFriendlyByteBuf, Wire> CODEC = StreamCodec.ofMember(Wire::encode, Wire::decode);

    private void encode(RegistryFriendlyByteBuf buf) {
        buf.writeByte(op);
        buf.writeUUID(owner);
        buf.writeVarInt(value);
        buf.writeByteArray(bytes);
    }

    private static Wire decode(RegistryFriendlyByteBuf buf) {
        return new Wire(buf.readUnsignedByte(), buf.readUUID(), buf.readVarInt(), buf.readByteArray(CHUNK));
    }

    static Wire control(int op) { return new Wire(op, NONE, 0, EMPTY); }
    static Wire ready() { return new Wire(READY, NONE, MODE_SESSION, EMPTY); }
    static Wire failed(int reason) { return new Wire(FAILED, NONE, reason, EMPTY); }

    @Override public Type<Wire> type() { return TYPE; }
}
