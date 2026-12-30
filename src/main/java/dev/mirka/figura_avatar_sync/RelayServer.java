package dev.mirka.figura_avatar_sync;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;
import org.slf4j.Logger;

public final class RelayServer {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<UUID, Member> MEMBERS = new HashMap<>();
    /** Cloud-like store: publications survive owner disconnect and server restarts until explicitly deleted. */
    private static final Map<UUID, byte[]> PUBLISHED = new HashMap<>();
    /** Identical avatars share one in-memory blob, keyed by canonical NBT fingerprint. */
    private static final Map<UUID, String> PUBLISHED_HASH = new HashMap<>();
    private static final Map<String, byte[]> BLOBS = new HashMap<>();
    private static final Map<String, Integer> BLOB_REFS = new HashMap<>();
    /** Avatar metadata (name, authors) extracted for admin inspection. */
    private static final Map<UUID, String[]> PUBLISHED_META = new HashMap<>();
    /** Server-local relay denylist for rule-breaking avatars; admins bypass it. */
    private static final Set<UUID> DENIED = new HashSet<>();
    private static final MemoryBudget BUDGET = new MemoryBudget(Wire.MAX_TOTAL_BYTES, Wire.MAX_PENDING_UPLOADS);
    /** Operator node for the stored-avatar panel: LuckPerms/PermissionAPI and FTB Ranks use this name. */
    static final String ADMIN_NODE_NAME = LocalRelay.MOD_ID + ".admin";
    static final PermissionNode<Boolean> ADMIN_NODE = new PermissionNode<>(
            ResourceLocation.fromNamespaceAndPath(LocalRelay.MOD_ID, "admin"),
            PermissionTypes.BOOLEAN,
            (player, uuid, contexts) -> false);
    private static volatile boolean lpLookupTried;
    private static Method lpGet, lpGetUserManager, lpGetUser, lpGetCachedData, lpGetPermissionData, lpCheckPermission, lpGetBoolean;
    private static volatile boolean ftbLookupTried;
    private static Method ftbGetPermissionValue, ftbAsBoolean, ftbAsBooleanOrFalse;
    private static MinecraftServer activeServer;
    private static Path publishedDir;

    private static final class Member {
        final Connection connection;
        final UUID playerId;
        Assembly staging;
        long lastHello, lastUpload, pingWindow;
        int pingCount, pingBytes;
        Member(Connection connection, UUID playerId) {
            this.connection = connection;
            this.playerId = playerId;
        }
    }

    private static final DeliveryQueue DELIVERY = new DeliveryQueue();
    private static PublicationWriter writer;

    static void started(MinecraftServer server) {
        reset();
        writer = new PublicationWriter();
        activeServer = server;
        publishedDir = server.getWorldPath(LevelResource.ROOT).resolve("figura_avatar_sync").resolve("published");
        loadDenied();
        int loaded = loadPersisted();
        LOGGER.info("Figura avatar sharing enabled for this Minecraft server");
        if (loaded > 0) LOGGER.info("Loaded {} persisted avatar publication(s)", loaded);
    }

    static void receive(Wire msg, IPayloadContext ctx) {
        if (!(ctx.player() instanceof ServerPlayer player) || ctx.connection() == null
                || !Wire.NONE.equals(msg.owner()) || player.getServer() != activeServer) return;
        UUID id = player.getUUID();
        MinecraftServer server = player.getServer();
        if (server == null) return;
        Member member = MEMBERS.get(id);
        if (msg.op() == Wire.HELLO) {
            if (member != null && member.connection != ctx.connection()) {
                dropMember(id, member);
                member = null;
            }
            long now = System.nanoTime();
            if (member == null) {
                member = new Member(ctx.connection(), id);
                MEMBERS.put(id, member);
            } else if (now - member.lastHello < 3_000_000_000L) {
                return;
            }
            member.lastHello = now;
            PacketDistributor.sendToPlayer(player, ready(player));
            for (UUID blocked : DENIED)
                PacketDistributor.sendToPlayer(player, new Wire(Wire.BLOCK_STATE, blocked, 1, Wire.EMPTY));
            // Offline publications remain available for private admin previews.
            for (Map.Entry<UUID, byte[]> e : List.copyOf(PUBLISHED.entrySet())) {
                if (!id.equals(e.getKey())) transfer(player, e.getKey());
            }
            // Converge current members on this player's stored publication (missed while offline).
            byte[] own = PUBLISHED.get(id);
            if (own != null) {
                for (UUID targetId : List.copyOf(MEMBERS.keySet())) {
                    if (targetId.equals(id)) continue;
                    ServerPlayer target = recipient(server, targetId);
                    if (target != null) transfer(target, id);
                }
            }
            return;
        }
        if (member == null || member.connection != ctx.connection() || !member.playerId.equals(id)) {
            return;
        }
        // Keep a blocked player connected as a viewer and retain admin access for self-unblocking.
        if (DENIED.contains(id) && Wire.blockedAction(msg.op())) return;
        long now = System.nanoTime();
        switch (msg.op()) {
            case Wire.BEGIN -> handleBegin(player, member, msg, now);
            case Wire.CHUNK_DATA -> handleChunk(server, player, id, member, msg, now);
            case Wire.REMOVE -> deletePublication(server, id, member);
            case Wire.OFF -> dropMember(id, member);
            case Wire.PING, Wire.SYNC_PING -> handlePing(server, id, member, msg, now);
            case Wire.ADMIN_PREVIEW -> sendPreview(player, msg);
            case Wire.ADMIN_REQUEST -> { if (isAdmin(player)) sendAdminList(player); }
            case Wire.ADMIN_DELETE -> handleAdminDelete(server, player, msg);
            case Wire.ADMIN_RESEND -> handleAdminResend(server, player, msg);
            case Wire.ADMIN_BLOCK -> handleAdminBlock(server, player, msg);
            case Wire.ADMIN_RESEND_ALL -> handleAdminResendAll(server, player);
            case Wire.ADMIN_CLEAR_ALL -> handleAdminClearAll(server, player);
            case Wire.RELOAD_REQUEST -> handleReloadRequest(server, player, id, member);
            default -> {}
        }
    }

    private static void handleBegin(ServerPlayer player, Member member, Wire msg, long now) {
        if (member.lastUpload != 0 && now - member.lastUpload < 3_000_000_000L) {
            PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_RATE));
            return;
        }
        if (msg.value() < 1 || msg.value() > Wire.MAX_AVATAR) {
            PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_SIZE));
            return;
        }
        member.lastUpload = now;
        // A new BEGIN replaces an abandoned staging buffer; release it before reserving again.
        if (member.staging != null) {
            BUDGET.releasePending(member.staging.data.length);
            member.staging = null;
        }
        if (!BUDGET.hasPendingSlot()) {
            PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_PENDING));
            return;
        }
        if (msg.value() > BUDGET.remaining() || !BUDGET.reservePending(msg.value())) {
            PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_MEMORY));
            return;
        }
        member.staging = new Assembly(msg.value());
    }

    private static void handleChunk(MinecraftServer server, ServerPlayer player, UUID id, Member member, Wire msg, long now) {
        Assembly in = member.staging;
        if (in == null) return;
        if (!in.append(msg.value(), msg.bytes(), now)) {
            int size = in.data.length;
            boolean timedOut = in.expired(now);
            member.staging = null;
            BUDGET.releasePending(size);
            PacketDistributor.sendToPlayer(player, Wire.failed(timedOut ? Wire.FAIL_TIMEOUT : Wire.FAIL_FORMAT));
            return;
        }
        if (!in.complete()) return;
        member.staging = null;
        byte[] body = in.data;
        var tag = AvatarBytes.decode(body);
        if (tag == null) {
            BUDGET.releasePending(body.length);
            PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_FORMAT));
            return;
        }
        // Legacy raw uploads from older clients are normalized to the compressed form.
        if (!AvatarBytes.isCompressed(body)) {
            int reserved = body.length;
            try {
                body = AvatarBytes.encode(tag);
            } catch (IOException e) {
                BUDGET.releasePending(reserved);
                PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_FORMAT));
                return;
            }
            if (body.length != reserved) {
                BUDGET.releasePending(reserved);
                if (body.length > BUDGET.remaining() || !BUDGET.reservePending(body.length)) {
                    PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_MEMORY));
                    return;
                }
            }
        }
        // Reservation becomes stored memory; the pending slot is released.
        BUDGET.completePending();
        String key = blobKey(tag, body);
        byte[] canonical = BLOBS.get(key);
        boolean duplicate = canonical != null;
        if (!duplicate) {
            canonical = body;
            BLOBS.put(key, canonical);
        } else {
            // Identical avatar already stored once: this reservation adds no new stored bytes.
            BUDGET.releaseStored(body.length);
        }
        String oldKey = PUBLISHED_HASH.get(id);
        if (oldKey == null || !oldKey.equals(key)) {
            BLOB_REFS.merge(key, 1, Integer::sum);
            if (oldKey != null) releaseBlobRef(oldKey);
        }
        PUBLISHED_HASH.put(id, key);
        DELIVERY.cancelOwner(id);
        PUBLISHED.put(id, canonical);
        PUBLISHED_META.put(id, metaOf(tag));
        body = canonical;
        savePersisted(id, body);
        for (UUID targetId : List.copyOf(MEMBERS.keySet())) {
            if (targetId.equals(id)) continue;
            ServerPlayer target = recipient(server, targetId);
            if (target != null) transfer(target, id);
        }
        broadcastAdmin(server, adminListWire(publication(id)));
        PacketDistributor.sendToPlayer(player, Wire.control(Wire.PUBLISHED));
    }

    private static void handleAdminResend(MinecraftServer server, ServerPlayer player, Wire msg) {
        if (!isAdmin(player) || msg.bytes() == null || msg.bytes().length != 16) return;
        var buf = java.nio.ByteBuffer.wrap(msg.bytes());
        UUID target = new UUID(buf.getLong(), buf.getLong());
        refreshViewers(server, target);
    }

    /** Apply the committed moderation state once, without a second client request. */
    private static void refreshViewers(MinecraftServer server, UUID target) {
        if (DENIED.contains(target)) {
            broadcast(server, target, new Wire(Wire.REMOVE, target, 0, Wire.EMPTY), false);
            return;
        }
        byte[] body = PUBLISHED.get(target);
        if (body == null) return;
        for (UUID memberId : List.copyOf(MEMBERS.keySet())) {
            if (memberId.equals(target)) continue;
            ServerPlayer recipient = recipient(server, memberId);
            if (recipient != null) transfer(recipient, target);
        }
    }

    private static void handleAdminBlock(MinecraftServer server, ServerPlayer player, Wire msg) {
        if (!isAdmin(player) || msg.bytes() == null || msg.bytes().length != 16) return;
        var buf = java.nio.ByteBuffer.wrap(msg.bytes());
        UUID target = new UUID(buf.getLong(), buf.getLong());
        boolean nowDenied;
        if (DENIED.contains(target)) {
            DENIED.remove(target);
            nowDenied = false;
        } else {
            DENIED.add(target);
            nowDenied = true;
        }
        if (nowDenied) DELIVERY.cancelOwner(target);
        saveDenied();
        LOGGER.info("Figura relay {} for {} by {}", nowDenied ? "blocked" : "unblocked", target, player.getUUID());
        Member member = MEMBERS.get(target);
        if (nowDenied && member != null && member.staging != null) {
            BUDGET.releasePending(member.staging.data.length);
            member.staging = null;
        }
        broadcast(server, target, new Wire(Wire.BLOCK_STATE, target, nowDenied ? 1 : 0, Wire.EMPTY), true);
        refreshViewers(server, target);
        PublicationInfo info = publication(target);
        if (info != null) {
            broadcastAdmin(server, adminListWire(info));
            ServerPlayer owner = recipient(server, target);
            if (!nowDenied && owner != null) transfer(owner, target);
        } else if (!nowDenied) {
            broadcastAdmin(server, new Wire(Wire.ADMIN_REMOVE, target, 0, Wire.EMPTY));
        }
    }

    private static void sendPreview(ServerPlayer player, Wire msg) {
        if (!isAdmin(player) || msg.bytes().length != 16) return;
        var buf = java.nio.ByteBuffer.wrap(msg.bytes());
        UUID id = new UUID(buf.getLong(), buf.getLong());
        byte[] body = PUBLISHED.get(id);
        if (body == null) return;
        DELIVERY.offer(player.getUUID(), id, true);
    }

    private static void handleAdminResendAll(MinecraftServer server, ServerPlayer player) {
        if (!isAdmin(player)) return;
        for (Map.Entry<UUID, byte[]> e : List.copyOf(PUBLISHED.entrySet())) {
            if (server.getPlayerList().getPlayer(e.getKey()) == null) continue;
            for (UUID memberId : List.copyOf(MEMBERS.keySet())) {
                if (memberId.equals(e.getKey())) continue;
                ServerPlayer recipient = recipient(server, memberId);
                if (recipient != null) transfer(recipient, e.getKey());
            }
        }
    }

    private static void handleAdminClearAll(MinecraftServer server, ServerPlayer player) {
        if (!isAdmin(player)) return;
        int count = PUBLISHED.size();
        for (UUID id : List.copyOf(PUBLISHED.keySet())) {
            deletePublication(server, id, MEMBERS.get(id), true);
        }
        if (count > 0) LOGGER.info("Figura relay: admin {} cleared {} stored avatar(s)", player.getUUID(), count);
    }

    private static String[] metaOf(net.minecraft.nbt.CompoundTag tag) {
        String name = "";
        String authors = "";
        try {
            var meta = tag.getCompound("metadata");
            name = sanitizeMeta(meta.getString("name"), 64);
            authors = sanitizeMeta(meta.getString("authors"), 128);
        } catch (RuntimeException ignored) {
        }
        return new String[]{name, authors};
    }

    private static String sanitizeMeta(String value, int max) {
        if (value == null) return "";
        String clean = value.replaceAll("\\s+", " ").trim();
        return clean.length() > max ? clean.substring(0, max) : clean;
    }

    private static Path deniedFile() {
        return publishedDir == null ? null : publishedDir.getParent().resolve("denied.txt");
    }

    private static void loadDenied() {
        Path file = deniedFile();
        if (file == null || !Files.isRegularFile(file)) return;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                try {
                    DENIED.add(UUID.fromString(line.trim()));
                } catch (RuntimeException ignored) {
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Could not load relay denylist", e);
        }
    }

    private static void saveDenied() {
        Path file = deniedFile();
        if (file == null) return;
        String snapshot = DENIED.stream().map(UUID::toString).sorted()
                .collect(java.util.stream.Collectors.joining("\n"));
        writer.submit(file, snapshot.getBytes(StandardCharsets.UTF_8));
    }

    private static void handleReloadRequest(MinecraftServer server, ServerPlayer player, UUID id, Member member) {
        if (member.staging != null) {
            BUDGET.releasePending(member.staging.data.length);
            member.staging = null;
        }
        byte[] body = PUBLISHED.get(id);
        if (body == null) {
            PacketDistributor.sendToPlayer(player, new Wire(Wire.REMOVE, id, 0, Wire.EMPTY));
            return;
        }
        transfer(player, id);
    }

    private static void handlePing(MinecraftServer server, UUID id, Member member, Wire msg, long now) {
        if (!PUBLISHED.containsKey(id) || msg.bytes().length > Wire.MAX_PING) return;
        if (now - member.pingWindow >= 1_000_000_000L) {
            member.pingWindow = now;
            member.pingBytes = 0;
            member.pingCount = 0;
        }
        if (member.pingCount >= 32 || member.pingBytes + msg.bytes().length > 1024) return;
        member.pingCount++;
        member.pingBytes += msg.bytes().length;
        broadcast(server, id, new Wire(Wire.PING, id, msg.value(), msg.bytes()), msg.op() == Wire.SYNC_PING);
    }

    /** Explicit Delete/clear: forget the stored publication everywhere and on disk, then notify. */
    private static boolean deletePublication(MinecraftServer server, UUID id, Member member) {
        return deletePublication(server, id, member, false);
    }

    private static boolean deletePublication(MinecraftServer server, UUID id, Member member, boolean includeOwner) {
        if (member != null && member.staging != null) {
            BUDGET.releasePending(member.staging.data.length);
            member.staging = null;
        }
        DELIVERY.cancelOwner(id);
        byte[] old = PUBLISHED.remove(id);
        String key = PUBLISHED_HASH.remove(id);
        PUBLISHED_META.remove(id);
        if (old == null) return false;
        if (key != null) releaseBlobRef(key);
        else BUDGET.releaseStored(old.length);
        deletePersisted(id);
        broadcast(server, id, new Wire(Wire.REMOVE, id, 0, Wire.EMPTY), includeOwner);
        broadcastAdmin(server, DENIED.contains(id) ? adminListWire(blockedEntry(id))
                : new Wire(Wire.ADMIN_REMOVE, id, 0, Wire.EMPTY));
        return true;
    }

    /** Admin deletion also notifies the owner so its client drops the shared/auto-republish state. */
    static boolean adminDelete(MinecraftServer server, UUID id) {
        if (server == null || id == null) return false;
        return deletePublication(server, id, MEMBERS.get(id), true);
    }

    private static String blobKey(net.minecraft.nbt.CompoundTag tag, byte[] body) {
        String fingerprint = AvatarFingerprint.sha256(tag);
        if (fingerprint != null) return fingerprint;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            return "raw-" + body.length + "-" + Arrays.hashCode(body);
        }
    }

    private static void releaseBlobRef(String key) {
        int refs = BLOB_REFS.getOrDefault(key, 0) - 1;
        if (refs > 0) {
            BLOB_REFS.put(key, refs);
            return;
        }
        BLOB_REFS.remove(key);
        byte[] blob = BLOBS.remove(key);
        if (blob != null) BUDGET.releaseStored(blob.length);
    }

    /** Ends the session only. The stored publication stays, like an equipped cloud avatar. */
    private static void dropMember(UUID id, Member member) {
        if (member.staging != null) {
            BUDGET.releasePending(member.staging.data.length);
            member.staging = null;
        }
        if (MEMBERS.remove(id, member)) DELIVERY.cancelViewer(id);
    }

    private static ServerPlayer recipient(MinecraftServer server, UUID id) {
        if (server == null) return null;
        Member member = MEMBERS.get(id);
        ServerPlayer target = server.getPlayerList().getPlayer(id);
        if (target == null || member == null || target.connection.getConnection() != member.connection) return null;
        return target;
    }

    private static void broadcast(MinecraftServer server, UUID owner, Wire msg, boolean includeSender) {
        if (server == null) return;
        for (UUID id : List.copyOf(MEMBERS.keySet())) {
            if (!includeSender && id.equals(owner)) continue;
            ServerPlayer target = recipient(server, id);
            if (target != null) PacketDistributor.sendToPlayer(target, msg);
        }
    }

    static boolean isAdmin(ServerPlayer player) {
        if (player == null) return false;
        // Vanilla permission level 2+ (the singleplayer host has level 4).
        if (player.hasPermissions(2)) return true;
        // NeoForge PermissionAPI: LuckPerms' NeoForge handler resolves this node from LuckPerms data.
        try {
            if (Boolean.TRUE.equals(PermissionAPI.getPermission(player, ADMIN_NODE))) return true;
        } catch (Throwable ignored) {
        }
        return hasLuckPermsPermission(player) || hasFtbRanksPermission(player);
    }

    private static boolean hasLuckPermsPermission(ServerPlayer player) {
        try {
            if (!lpLookupTried) initLuckPermsLookup();
            if (lpGet == null) return false;
            Object luckPerms = lpGet.invoke(null);
            if (luckPerms == null) return false;
            Object future = lpGetUser.invoke(lpGetUserManager.invoke(luckPerms), player.getUUID());
            Object user = future instanceof CompletableFuture<?> cf ? (cf.isDone() ? cf.getNow(null) : null) : future;
            if (user == null) return false;
            Object permissionData = lpGetPermissionData.invoke(lpGetCachedData.invoke(user));
            Object tristate = lpCheckPermission.invoke(permissionData, ADMIN_NODE_NAME);
            return tristate != null && Boolean.TRUE.equals(lpGetBoolean.invoke(tristate));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void initLuckPermsLookup() {
        synchronized (RelayServer.class) {
            if (lpLookupTried) return;
            lpLookupTried = true;
            try {
                lpGet = Class.forName("net.luckperms.api.LuckPermsProvider").getMethod("get");
                lpGetUserManager = Class.forName("net.luckperms.api.LuckPerms").getMethod("getUserManager");
                lpGetUser = Class.forName("net.luckperms.api.manager.UserManager").getMethod("getUser", UUID.class);
                Method getCachedData = Class.forName("net.luckperms.api.model.User").getMethod("getCachedData");
                lpGetCachedData = getCachedData;
                lpGetPermissionData = getCachedData.getReturnType().getMethod("getPermissionData");
                lpCheckPermission = lpGetPermissionData.getReturnType().getMethod("checkPermission", String.class);
                lpGetBoolean = lpCheckPermission.getReturnType().getMethod("getBoolean");
            } catch (Throwable ignored) {
                lpGet = null;
            }
        }
    }

    private static boolean hasFtbRanksPermission(ServerPlayer player) {
        try {
            if (!ftbLookupTried) initFtbRanksLookup();
            if (ftbGetPermissionValue == null) return false;
            Object value = ftbGetPermissionValue.invoke(null, player, ADMIN_NODE_NAME);
            if (value == null) return false;
            if (ftbAsBoolean != null) {
                Object result = ftbAsBoolean.invoke(value);
                if (result instanceof Boolean bool) return bool;
                if (result instanceof Optional<?> optional) return Boolean.TRUE.equals(optional.orElse(null));
            }
            return ftbAsBooleanOrFalse != null && Boolean.TRUE.equals(ftbAsBooleanOrFalse.invoke(value));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void initFtbRanksLookup() {
        synchronized (RelayServer.class) {
            if (ftbLookupTried) return;
            ftbLookupTried = true;
            try {
                ftbGetPermissionValue = Class.forName("dev.ftb.mods.ftbranks.api.FTBRanksAPI")
                        .getMethod("getPermissionValue", ServerPlayer.class, String.class);
                Class<?> permissionValue = Class.forName("dev.ftb.mods.ftbranks.api.PermissionValue");
                try {
                    ftbAsBoolean = permissionValue.getMethod("asBoolean");
                } catch (NoSuchMethodException ignored) {
                }
                try {
                    ftbAsBooleanOrFalse = permissionValue.getMethod("asBooleanOrFalse");
                } catch (NoSuchMethodException ignored) {
                }
            } catch (Throwable ignored) {
                ftbGetPermissionValue = null;
            }
        }
    }

    private static Wire ready(ServerPlayer player) {
        int mode = Wire.MODE_SESSION;
        if (isAdmin(player)) mode |= Wire.MODE_ADMIN;
        return new Wire(Wire.READY, Wire.NONE, mode, Wire.EMPTY);
    }

    private static void broadcastAdmin(MinecraftServer server, Wire msg) {
        if (server == null) return;
        for (UUID id : List.copyOf(MEMBERS.keySet())) {
            ServerPlayer target = recipient(server, id);
            if (target != null && isAdmin(target)) PacketDistributor.sendToPlayer(target, msg);
        }
    }

    private static PublicationInfo blockedEntry(UUID id) {
        return new PublicationInfo(id, "", 0, true, "", "");
    }

    private static void sendAdminList(ServerPlayer player) {
        for (UUID id : DENIED)
            if (!PUBLISHED.containsKey(id)) PacketDistributor.sendToPlayer(player, adminListWire(blockedEntry(id)));
        for (PublicationInfo info : publications()) {
            PacketDistributor.sendToPlayer(player, adminListWire(info));
        }
        String totals = storedBytes() + ":" + blobCount() + ":" + budgetPending();
        PacketDistributor.sendToPlayer(player, new Wire(Wire.ADMIN_END, Wire.NONE, publishedCount(), totals.getBytes(StandardCharsets.UTF_8)));
    }

    private static Wire adminListWire(PublicationInfo info) {
        String payload = info.hash() + "\n" + (info.denied() ? "1" : "0") + "\n" + info.name() + "\n" + info.authors();
        return new Wire(Wire.ADMIN_LIST, info.id(), info.size(), payload.getBytes(StandardCharsets.UTF_8));
    }

    private static void handleAdminDelete(MinecraftServer server, ServerPlayer player, Wire msg) {
        if (!isAdmin(player) || msg.bytes() == null || msg.bytes().length != 16) return;
        var buf = java.nio.ByteBuffer.wrap(msg.bytes());
        UUID target = new UUID(buf.getLong(), buf.getLong());
        adminDelete(server, target);
    }

    private static void transfer(ServerPlayer to, UUID owner) {
        if (!DENIED.contains(owner) && activeServer.getPlayerList().getPlayer(owner) != null)
            DELIVERY.offer(to.getUUID(), owner, false);
    }

    private static int sendSlice(DeliveryQueue.Key key, int offset, int maxChunks) {
        ServerPlayer to = recipient(activeServer, key.viewer());
        UUID owner = key.owner();
        byte[] body = PUBLISHED.get(owner);
        if (to == null || body == null) return 0;
        if (key.preview()) {
            if (!isAdmin(to)) return 0;
        } else if (DENIED.contains(owner) || activeServer.getPlayerList().getPlayer(owner) == null) {
            return 0;
        }
        if (offset == 0) PacketDistributor.sendToPlayer(to, new Wire(
                key.preview() ? Wire.PREVIEW_BEGIN : Wire.BEGIN, owner, body.length, Wire.EMPTY));
        for (int i = 0; i < maxChunks && offset < body.length; i++) {
            int end = Math.min(body.length, offset + Wire.CHUNK);
            PacketDistributor.sendToPlayer(to, new Wire(key.preview() ? Wire.PREVIEW_CHUNK : Wire.CHUNK_DATA,
                    owner, offset, Arrays.copyOfRange(body, offset, end)));
            offset = end;
        }
        return offset == body.length ? 0 : offset;
    }

    private static Path persistedFile(UUID id) {
        return publishedDir == null ? null : publishedDir.resolve(id + ".nbt");
    }

    private static int loadPersisted() {
        if (publishedDir == null || !Files.isDirectory(publishedDir)) return 0;
        int loaded = 0;
        try (Stream<Path> stream = Files.list(publishedDir)) {
            List<Path> files = stream
                    .filter(p -> p.getFileName().toString().endsWith(".nbt"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            for (Path file : files) {
                UUID id;
                try {
                    String name = file.getFileName().toString();
                    id = UUID.fromString(name.substring(0, name.length() - 4));
                } catch (RuntimeException e) {
                    continue;
                }
                long size = Files.size(file);
                if (size < 1 || size > Wire.MAX_AVATAR) {
                    LOGGER.warn("Ignoring persisted avatar {} with invalid size {}", id, size);
                    continue;
                }
                byte[] body = Files.readAllBytes(file);
                var tag = AvatarBytes.decode(body);
                if (body.length != size || tag == null) {
                    LOGGER.warn("Ignoring invalid persisted avatar {}", id);
                    continue;
                }
                boolean migrated = false;
                if (!AvatarBytes.isCompressed(body)) {
                    try {
                        body = AvatarBytes.encode(tag);
                        migrated = true;
                    } catch (IOException e) {
                        LOGGER.warn("Ignoring persisted avatar {} that cannot be migrated", id);
                        continue;
                    }
                }
                if (!BUDGET.reservePending(body.length)) {
                    LOGGER.warn("Skipping persisted avatar {}: relay memory budget is full", id);
                    continue;
                }
                BUDGET.completePending();
                String key = blobKey(tag, body);
                byte[] canonical = BLOBS.get(key);
                if (canonical == null) {
                    canonical = body;
                    BLOBS.put(key, canonical);
                } else {
                    BUDGET.releaseStored(body.length);
                }
                BLOB_REFS.merge(key, 1, Integer::sum);
                PUBLISHED_HASH.put(id, key);
                PUBLISHED.put(id, canonical);
                PUBLISHED_META.put(id, metaOf(tag));
                if (migrated) savePersisted(id, canonical);
                loaded++;
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not load persisted avatar publications", e);
        }
        return loaded;
    }

    private static void savePersisted(UUID id, byte[] body) {
        Path target = persistedFile(id);
        if (target != null) writer.submit(target, body);
    }

    private static void deletePersisted(UUID id) {
        Path target = persistedFile(id);
        if (target != null) writer.submit(target, null);
    }

    /** Drop stale memberships and abandoned staging buffers; stored publications persist like cloud equipment. */
    static void tick() {
        if (MEMBERS.isEmpty()) return;
        long now = System.nanoTime();
        MinecraftServer server = activeServer;
        for (UUID id : List.copyOf(MEMBERS.keySet())) {
            if (recipient(server, id) == null) {
                Member member = MEMBERS.get(id);
                if (member != null) dropMember(id, member);
            }
        }
        DELIVERY.tick(RelayServer::sendSlice);
        Iterator<Map.Entry<UUID, Member>> it = MEMBERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Member> e = it.next();
            Member member = e.getValue();
            Assembly staging = member.staging;
            if (staging != null && staging.expired(now)) {
                BUDGET.releasePending(staging.data.length);
                member.staging = null;
                ServerPlayer player = recipient(server, e.getKey());
                if (player != null) PacketDistributor.sendToPlayer(player, Wire.failed(Wire.FAIL_TIMEOUT));
            }
        }
    }

    static void logout(Player p) {
        if (!(p instanceof ServerPlayer serverPlayer)) return;
        Member member = MEMBERS.get(p.getUUID());
        if (member != null && serverPlayer.connection.getConnection() == member.connection) {
            dropMember(p.getUUID(), member);
        }
    }

    static void reset() {
        DELIVERY.clear();
        if (writer != null) writer.close();
        writer = null;
        MEMBERS.clear();
        PUBLISHED.clear();
        PUBLISHED_HASH.clear();
        BLOBS.clear();
        BLOB_REFS.clear();
        PUBLISHED_META.clear();
        DENIED.clear();
        BUDGET.reset();
        activeServer = null;
        publishedDir = null;
    }

    record PublicationInfo(UUID id, String hash, int size, boolean denied, String name, String authors) {}

    static List<PublicationInfo> publications() {
        List<PublicationInfo> out = new ArrayList<>();
        for (Map.Entry<UUID, byte[]> e : PUBLISHED.entrySet()) {
            out.add(publication(e.getKey()));
        }
        out.sort(Comparator.comparing(p -> p.id().toString()));
        return List.copyOf(out);
    }

    static PublicationInfo publication(UUID id) {
        byte[] body = PUBLISHED.get(id);
        if (body == null) return null;
        String[] meta = PUBLISHED_META.getOrDefault(id, new String[]{"", ""});
        return new PublicationInfo(id, PUBLISHED_HASH.getOrDefault(id, ""), body.length,
                DENIED.contains(id), meta[0], meta[1]);
    }

    static int blobCount() { return BLOBS.size(); }

    static long storedBytes() {
        long total = 0;
        for (byte[] blob : BLOBS.values()) total += blob.length;
        return total;
    }

    // Package-private inspection helpers for validation tests / diagnostics.
    static long budgetUsed() { return BUDGET.used(); }
    static int budgetPending() { return BUDGET.pending(); }
    static int memberCount() { return MEMBERS.size(); }
    static int publishedCount() { return PUBLISHED.size(); }
}

