package dev.mirka.figura_avatar_sync;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.avatar.AvatarManager;
import org.figuramc.figura.avatar.local.LocalAvatarFetcher;
import org.figuramc.figura.gui.FiguraToast;

@EventBusSubscriber(modid=LocalRelay.MOD_ID, value=Dist.CLIENT)
public final class RelayClient {
    private static volatile boolean ready, shared, relayActive, cloudBypass, serverAdmin, adminListLoaded;
    private static volatile long adminStoredBytes;
    private static volatile int adminBlobCount, adminPending;
    private static volatile int sharedRevision, lastFailure;
    private static boolean publishing;
    private static boolean awaitingReload;
    private static long reloadRequestedAt;
    private static Connection greeted;
    private static long helloRetryAt;
    private static final Map<UUID, Assembly> INCOMING = new HashMap<>();
    private static final Map<UUID, AdminEntry> ADMIN_PUBLICATIONS = new ConcurrentHashMap<>();

    /** One stored publication as reported to an operator client for the Figura admin panel. */
    public record AdminEntry(UUID id, int size, String hash, boolean denied, String name, String authors) {}
    private static final MemoryBudget INCOMING_BUDGET = new MemoryBudget(Wire.MAX_TOTAL_BYTES, Wire.MAX_PENDING_UPLOADS);
    private static final Set<UUID> DISPLAYED = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static boolean paused;
    private static final Set<UUID> BLOCKED = ConcurrentHashMap.newKeySet();
    private static volatile UUID blockedSelf;
    private static volatile boolean localOnly;
    private static boolean confirming;

    public static boolean isBlocked() { return blockedSelf != null; }
    public static boolean blocked(UUID id) { return id != null && BLOCKED.contains(id); }
    public static boolean hidden(UUID id) {
        return blocked(id) && !(localOnly && id.equals(blockedSelf));
    }

    public static boolean interceptSelection(Path path) {
        if (!isBlocked() || confirming) return false;
        if (path == null) {
            localOnly = false;
            return false;
        }
        if (isRestoringSelection() || isAutomaticLocalLoad()) return !localOnly;
        var mc = Minecraft.getInstance();
        if (!(mc.screen instanceof BlockScreen)) mc.setScreen(new BlockScreen(mc.screen, path, conn()));
        return true;
    }

    static void acceptLocal(Path path, Connection session) {
        if (!isBlocked() || session == null || conn() != session) return;
        localOnly = true;
        confirming = true;
        try {
            AvatarManager.loadLocalAvatar(path);
        } finally {
            confirming = false;
        }
    }

    private static void blockState(UUID id, UUID self, boolean denied) {
        if (Minecraft.getInstance().screen instanceof AdminScreen screen) screen.invalidatePreview(id);
        if (denied) BLOCKED.add(id);
        else BLOCKED.remove(id);
        Assembly a = INCOMING.remove(id);
        if (a != null) INCOMING_BUDGET.releasePending(a.data.length);
        DISPLAYED.remove(id);
        if (id.equals(self)) {
            blockedSelf = denied ? id : null;
            localOnly = false;
            selectionRestoreFor = conn();
            shared = publishing = false;
            pendingUpload = null;
            awaitingReload = !denied;
            reloadRequestedAt = System.nanoTime();
            AvatarManager.localUploaded = false;
            if (denied) forgetPublication();
            else if (Minecraft.getInstance().screen instanceof BlockScreen dialog) dialog.onClose();
        }
        AvatarManager.clearAvatars(id);
    }

    private static ClientAvatarState selectionState;
    private static Connection selectionRestoreFor;
    private static volatile boolean restoringSelection;
    private static final ThreadLocal<Integer> AUTOMATIC_LOCAL_LOAD = ThreadLocal.withInitial(() -> 0);
    private static PendingUpload pendingUpload;
    private static final Map<Avatar, String> FINGERPRINTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static Connection autoPublishConnection;
    private static String autoPublishKey;
    private static final Map<Path, ZipAvatar> ZIP_AVATARS = new ConcurrentHashMap<>();
    private record PendingUpload(UUID profile, String scope, String relative, String fingerprint) {}
    private record ZipAvatar(FileSystem fileSystem, Path avatarPath) {}

    private static boolean hasChannel(Connection c) {
        return c != null && NetworkRegistry.hasChannel(c, ConnectionProtocol.PLAY, Wire.TYPE.id());
    }
    private static Connection conn() {
        var c = Minecraft.getInstance().getConnection();
        if (c != null) return c.getConnection();
        // Figura calls NetworkStuff.auth() from Minecraft.setLevel before the local player exists.
        var level = Minecraft.getInstance().level;
        if (level instanceof dev.mirka.figura_avatar_sync.mixin.ClientLevelAccessor accessor) {
            var listener = accessor.getConnection();
            if (listener != null) return listener.getConnection();
        }
        return null;
    }

    /** A negotiated mod channel claims this session even if READY is missing or delayed. */
    public static boolean ownsRoute() { return hasChannel(conn()); }
    public static boolean isReady() { return ready && ownsRoute() && greeted == conn(); }
    public static boolean isShared() { return shared && isReady(); }
    /** True after READY until the connection is reset; also used off the render thread (e.g. FiguraSVC audio callbacks). */
    public static boolean isRelayActive() { return relayActive; }
    /** True while a relay-transferred avatar for this player is loaded; cloud fallback stays available otherwise. */
    public static boolean hasRelayAvatar(UUID id) { return id != null && DISPLAYED.contains(id); }
    /** Relay transfer ceiling, shown by the Wardrobe status widget while the relay is active. */
    public static int maxAvatarBytes() { return Wire.MAX_AVATAR; }
    /** One-shot window (synchronous call stack) where the separate Figura Cloud buttons use the original backend. */
    public static boolean beginCloudBypass() {
        boolean previous = cloudBypass;
        cloudBypass = true;
        return previous;
    }
    public static void endCloudBypass(boolean previous) { cloudBypass = previous; }
    public static boolean isCloudBypass() { return cloudBypass; }
    public static boolean isPublishing() { return publishing; }
    /** True when the server granted this player permission level 2+ for the stored-avatar panel. */
    public static boolean isServerAdmin() { return serverAdmin && isReady(); }
    public static boolean isAdminListLoaded() { return adminListLoaded; }
    public static java.util.List<AdminEntry> adminPublications() {
        return new java.util.ArrayList<>(ADMIN_PUBLICATIONS.values());
    }
    public static AdminEntry adminPublication(UUID id) {
        return id == null ? null : ADMIN_PUBLICATIONS.get(id);
    }
    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024));
    }
    public static void requestAdminList() {
        if (!isServerAdmin()) return;
        ADMIN_PUBLICATIONS.clear();
        adminListLoaded = false;
        adminStoredBytes = 0;
        adminBlobCount = 0;
        adminPending = 0;
        PacketDistributor.sendToServer(Wire.control(Wire.ADMIN_REQUEST));
    }
    public static long adminStoredBytes() { return adminStoredBytes; }
    public static int adminBlobCount() { return adminBlobCount; }
    public static int adminPending() { return adminPending; }
    public static int maxTotalBytes() { return Wire.MAX_TOTAL_BYTES; }
    public static void deleteStoredAvatar(UUID id) {
        if (!isServerAdmin() || id == null) return;
        PacketDistributor.sendToServer(new Wire(Wire.ADMIN_DELETE, Wire.NONE, 0, uuidBytes(id)));
    }
    /** Ask the server to re-send a stored avatar to all current viewers (admin panel Resend). */
    public static void resendStoredAvatar(UUID id) {
        if (!isServerAdmin() || id == null) return;
        PacketDistributor.sendToServer(new Wire(Wire.ADMIN_RESEND, Wire.NONE, 0, uuidBytes(id)));
    }
    /** Toggle the server-local relay denylist entry for a player (admin panel Block/Unblock). */
    public static void toggleBlockStored(UUID id) {
        if (!isServerAdmin() || id == null) return;
        PacketDistributor.sendToServer(new Wire(Wire.ADMIN_BLOCK, Wire.NONE, 0, uuidBytes(id)));
    }
    public static void resendAllStored() {
        if (!isServerAdmin()) return;
        PacketDistributor.sendToServer(Wire.control(Wire.ADMIN_RESEND_ALL));
    }
    public static void clearAllStored() {
        if (!isServerAdmin()) return;
        PacketDistributor.sendToServer(Wire.control(Wire.ADMIN_CLEAR_ALL));
    }
    private static byte[] uuidBytes(UUID id) {
        return ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
    static void requestPreview(UUID id) {
        if (isServerAdmin()) PacketDistributor.sendToServer(new Wire(Wire.ADMIN_PREVIEW, Wire.NONE, 0, uuidBytes(id)));
    }

    /** Reload the server-stored publication of the local player (Wardrobe server reload button). */
    public static void reloadFromServer() {
        if (isBlocked()) return;
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        if (!isReady()) { message(Messages.RELAY_DISABLED); return; }
        awaitingReload = true;
        reloadRequestedAt = System.nanoTime();
        shared = false;
        publishing = false;
        pendingUpload = null;
        DISPLAYED.remove(player.getUUID());
        AvatarManager.clearAvatars(player.getUUID());
        AvatarManager.localUploaded = false;
        PacketDistributor.sendToServer(Wire.control(Wire.RELOAD_REQUEST));
    }
    /** Forget that this player is shown from the relay (used before a Figura Cloud reload). */
    public static void clearRelayDisplay(UUID id) {
        if (id == null) return;
        DISPLAYED.remove(id);
        var player = Minecraft.getInstance().player;
        if (player != null && id.equals(player.getUUID())) awaitingReload = false;
    }
    /** Monotonic counter of successful uploads on the current connection (used by UI/tests). */
    public static int sharedRevision() { return sharedRevision; }
    public static int lastFailure() { return lastFailure; }
    public static boolean isRestoringSelection() { return restoringSelection; }
    /** Internal reloads (file watcher, reload command/config) must not look like a new selection. */
    public static void pushAutomaticLocalLoad() {
        AUTOMATIC_LOCAL_LOAD.set(AUTOMATIC_LOCAL_LOAD.get() + 1);
    }
    public static void popAutomaticLocalLoad() {
        int depth = AUTOMATIC_LOCAL_LOAD.get() - 1;
        if (depth <= 0) AUTOMATIC_LOCAL_LOAD.remove();
        else AUTOMATIC_LOCAL_LOAD.set(depth);
    }
    public static boolean isAutomaticLocalLoad() { return AUTOMATIC_LOCAL_LOAD.get() > 0; }

    /**
     * Wardrobe selection/unselect loads a local avatar. On a relay server that withdraws
     * any previous publication until Upload is pressed again. Reloading/keeping the same
     * selected avatar is not a new selection and keeps the publication intact.
     */
    public static void onLocalAvatarSelected(Path path) {
        if (isBlocked() || !rememberSelection(path)) return;
        if (!shared && !publishing) return;
        if (isReady()) PacketDistributor.sendToServer(Wire.control(Wire.REMOVE));
        shared = false;
        publishing = false;
        AvatarManager.localUploaded = false;
        message(Messages.SELECTION_WITHDREW);
    }

    private static boolean rememberSelection(Path path) {
        Minecraft mc = Minecraft.getInstance();
        // An explicit choice in this session wins over the automatic restore for this connection.
        selectionRestoreFor = conn();
        pendingUpload = null;
        if (mc.player == null) return false;
        try {
            UUID profile = mc.player.getUUID();
            ClientAvatarState state = selectionState(mc);
            Path selected = localFilesystemPath(path);
            String relative = selected == null ? null : ClientAvatarState.relativize(
                    LocalAvatarFetcher.getLocalAvatarDirectory(), selected);
            if (Objects.equals(state.relative(profile), relative)) return false;
            String scope = scopeKey(mc);
            if (scope != null) state.unpublish(profile, scope);
            if (relative == null) state.forget(profile);
            else state.remember(profile, relative);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static ClientAvatarState selectionState(Minecraft mc) {
        if (selectionState == null) {
            Path file = mc.gameDirectory.toPath().resolve("config").resolve("figura_avatar_sync")
                    .resolve("client_state.tsv");
            selectionState = ClientAvatarState.load(file);
        }
        return selectionState;
    }

    /**
     * Identity of the current world/server for publication restore. Singleplayer uses the
     * integrated world folder; multiplayer uses the server-list address and display name.
     */
    private static String scopeKey(Minecraft mc) {
        try {
            var singleplayer = mc.getSingleplayerServer();
            if (singleplayer != null) {
                Path world = singleplayer.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
                return "sp:" + world;
            }
            var server = mc.getCurrentServer();
            if (server == null) return null;
            return "mp:" + server.ip.length() + ":" + server.ip + server.name;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void forgetPublication() {
        pendingUpload = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        try {
            String scope = scopeKey(mc);
            if (scope != null) selectionState(mc).unpublish(mc.player.getUUID(), scope);
        } catch (RuntimeException ignored) {
        }
    }

    static String avatarFingerprint(Avatar avatar) {
        if (avatar == null || avatar.nbt == null) return null;
        synchronized (FINGERPRINTS) {
            String cached = FINGERPRINTS.get(avatar);
            if (cached != null) return cached;
        }
        String fingerprint = AvatarFingerprint.sha256(avatar.nbt);
        if (fingerprint != null) {
            synchronized (FINGERPRINTS) {
                FINGERPRINTS.put(avatar, fingerprint);
            }
        }
        return fingerprint;
    }

    /** Map a Wardrobe avatar path (including a path inside a zip FileSystem) to the real local file. */
    private static Path localFilesystemPath(Path path) {
        if (path == null) return null;
        if (path.getFileSystem() == FileSystems.getDefault()) return path;
        try {
            for (LocalAvatarFetcher.AvatarPath entry : LocalAvatarFetcher.ALL_AVATARS) {
                if (entry.getPath().getFileSystem() != path.getFileSystem()) continue;
                Path actual = entry.getTheActualPathForThis();
                if (actual != null && actual.getFileSystem() == FileSystems.getDefault()
                        && Files.isRegularFile(actual)) {
                    return actual;
                }
                Path folder = entry.getFolder();
                if (folder != null && folder.getFileSystem() == FileSystems.getDefault()
                        && Files.isRegularFile(folder)) {
                    return folder;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static Path loadableAvatarPath(Path saved) {
        if (saved == null) return null;
        if (Files.isDirectory(saved)) return saved;
        if (!Files.isRegularFile(saved)) return null;
        String name = saved.getFileName() == null ? "" : saved.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".zip")) return null;
        Path real = null;
        try {
            real = saved.toRealPath();
            // Prefer the zip FileSystem that Figura already mounted for its Wardrobe list.
            for (LocalAvatarFetcher.AvatarPath entry : LocalAvatarFetcher.ALL_AVATARS) {
                Path actual = entry.getTheActualPathForThis();
                if (actual == null || actual.getFileSystem() != FileSystems.getDefault()
                        || !Files.isRegularFile(actual)) continue;
                if (!actual.toRealPath().equals(real)) continue;
                Path entryPath = entry.getPath();
                if (Files.isRegularFile(entryPath.resolve("avatar.json"))) return entryPath;
                Path mounted = findAvatarDirectory(entryPath.getFileSystem().getPath("/"));
                if (mounted != null) return mounted;
            }
            ZipAvatar cached = ZIP_AVATARS.get(real);
            if (cached != null && Files.exists(cached.avatarPath())) return cached.avatarPath();
            FileSystem opened = FileSystems.newFileSystem(real);
            Path mounted = findAvatarDirectory(opened.getPath(""));
            if (mounted == null) {
                opened.close();
                return null;
            }
            ZipAvatar previous = ZIP_AVATARS.putIfAbsent(real, new ZipAvatar(opened, mounted));
            if (previous != null) {
                opened.close();
                return previous.avatarPath();
            }
            return mounted;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Path findAvatarDirectory(Path root) {
        if (root == null) return null;
        try {
            if (Files.isRegularFile(root.resolve("avatar.json"))) return root;
            try (Stream<Path> walk = Files.walk(root, 4)) {
                return walk.filter(Files::isDirectory)
                        .filter(p -> !p.equals(root))
                        .filter(p -> Files.isRegularFile(p.resolve("avatar.json")))
                        .sorted(Comparator.comparingInt(Path::getNameCount).thenComparing(Path::toString))
                        .findFirst()
                        .orElse(null);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void restoreSelection(Minecraft mc) {
        Connection c = conn();
        if (isBlocked() || mc.player == null || paused || c == null || !isReady() || selectionRestoreFor == c) return;
        selectionRestoreFor = c;
        try {
            Path saved = selectionState(mc).resolve(mc.player.getUUID(), LocalAvatarFetcher.getLocalAvatarDirectory());
            if (saved == null) return;
            Path avatarPath = loadableAvatarPath(saved);
            if (avatarPath == null) return;
            restoringSelection = true;
            try {
                AvatarManager.loadLocalAvatar(avatarPath);
            } finally {
                restoringSelection = false;
            }
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * Re-publish only an explicitly published avatar that is still the selected local avatar in
     * the same world/server scope and loads to the exact stored NBT fingerprint.
     */
    private static void autoPublish(Minecraft mc) {
        if (isBlocked() || !isReady() || paused || shared || publishing || mc.player == null) return;
        Connection c = conn();
        if (c == null) return;
        String scope = scopeKey(mc);
        if (scope == null) return;
        UUID profile = mc.player.getUUID();
        ClientAvatarState state = selectionState(mc);
        ClientAvatarState.Publication publication = state.publication(profile, scope);
        if (publication == null) return;
        if (!publication.relative().equals(state.relative(profile))) return;
        if (state.resolve(profile, LocalAvatarFetcher.getLocalAvatarDirectory()) == null) return;
        Avatar avatar = AvatarManager.getLoadedAvatar(profile);
        if (avatar == null || !profile.equals(avatar.owner) || !avatar.loaded || avatar.scriptError
                || avatar.nbt == null) return;
        String fingerprint = avatarFingerprint(avatar);
        if (fingerprint == null || !publication.fingerprint().equals(fingerprint)) return;
        String key = profile + "\t" + scope + "\t" + publication.relative() + "\t" + fingerprint;
        if (autoPublishConnection == c && key.equals(autoPublishKey)) return;
        autoPublishConnection = c;
        autoPublishKey = key;
        publish(avatar);
    }

    @SubscribeEvent public static void loggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        if (paused) return;
        beginHandshake(event.getConnection());
    }

    static final LimbBudget LIMB_BUDGET = new LimbBudget();
    static final FrameEvents LIMB_EVENTS = new FrameEvents();

    @SubscribeEvent public static void beginFrame(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
        LIMB_EVENTS.beginFrame();
        LIMB_BUDGET.beginFrame();
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        cleanupIncoming(System.nanoTime());
        if (awaitingReload && System.nanoTime() - reloadRequestedAt > 10_000_000_000L) awaitingReload = false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || paused) return;
        beginHandshake(conn());
        restoreSelection(mc);
        autoPublish(mc);
    }

    private static void beginHandshake(Connection c) {
        if (c == null || !hasChannel(c)) return;
        long now = System.nanoTime();
        if (greeted == c) {
            if (!ready && now - helloRetryAt >= 0) {
                helloRetryAt = now + 3_000_000_000L;
                PacketDistributor.sendToServer(Wire.control(Wire.HELLO));
            }
            return;
        }
        helloRetryAt = now + 3_000_000_000L;
        ready = false;
        relayActive = false;
        serverAdmin = false;
        adminListLoaded = false;
        adminStoredBytes = 0;
        adminBlobCount = 0;
        adminPending = 0;
        ADMIN_PUBLICATIONS.clear();
        shared = false;
        publishing = false;
        awaitingReload = false;
        pendingUpload = null;
        autoPublishConnection = null;
        autoPublishKey = null;
        sharedRevision = 0;
        lastFailure = 0;
        BLOCKED.clear();
        blockedSelf = null;
        localOnly = false;
        greeted = c;
        PacketDistributor.sendToServer(Wire.control(Wire.HELLO));
    }

    private static void cleanupIncoming(long now) {
        if (INCOMING.isEmpty()) return;
        Iterator<Map.Entry<UUID, Assembly>> it = INCOMING.entrySet().iterator();
        while (it.hasNext()) {
            Assembly a = it.next().getValue();
            if (a.expired(now)) {
                INCOMING_BUDGET.releasePending(a.data.length);
                it.remove();
            }
        }
    }

    @SubscribeEvent public static void disconnected(ClientPlayerNetworkEvent.LoggingOut event) {
        clear();
        BLOCKED.clear();
        blockedSelf = null;
        localOnly = false;
        paused = false;
        greeted = null;
        selectionRestoreFor = null;
    }
    private static void clear() {
        ready = false;
        relayActive = false;
        serverAdmin = false;
        adminListLoaded = false;
        adminStoredBytes = 0;
        adminBlobCount = 0;
        adminPending = 0;
        ADMIN_PUBLICATIONS.clear();
        shared = false;
        publishing = false;
        awaitingReload = false;
        pendingUpload = null;
        autoPublishConnection = null;
        autoPublishKey = null;
        sharedRevision = 0;
        lastFailure = 0;
        INCOMING.clear();
        INCOMING_BUDGET.reset();
        for (UUID id : DISPLAYED) AvatarManager.clearAvatars(id);
        DISPLAYED.clear();
        FINGERPRINTS.clear();
    }
    private static void message(String key, Object... args) {
        // Like stock Figura backend events, relay notices are toasts, not chat spam.
        boolean error = key.startsWith("figura_avatar_sync.message.failed")
                || key.equals(Messages.RELAY_DISABLED)
                || key.equals(Messages.SELECT_AVATAR)
                || key.equals(Messages.INVALID_AVATAR)
                || key.equals(Messages.PUBLISH_ERROR);
        FiguraToast.sendToast(Component.translatable(key, args),
                error ? FiguraToast.ToastType.ERROR : FiguraToast.ToastType.DEFAULT);
    }
    public static void receive(Wire msg, IPayloadContext ctx) {
        Connection c = conn();
        if (paused || c == null || ctx.connection() != greeted || ctx.connection() != c) return;
        if (msg.op() == Wire.READY) {
            if (!Wire.NONE.equals(msg.owner()) || ready) return;
            int mode = msg.value();
            if (mode != Wire.MODE_SESSION && mode != (Wire.MODE_SESSION | Wire.MODE_ADMIN)) return;
            ready = true;
            relayActive = true;
            serverAdmin = (mode & Wire.MODE_ADMIN) != 0;
            message(Messages.RELAY_ACTIVE);
            return;
        }
        if (!isReady()) return;
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        UUID self = player.getUUID();
        UUID owner = msg.owner();
        switch (msg.op()) {
            case Wire.BLOCK_STATE -> {
                if (!Wire.NONE.equals(owner) && (msg.value() == 0 || msg.value() == 1))
                    blockState(owner, self, msg.value() == 1);
            }
            case Wire.PREVIEW_BEGIN, Wire.PREVIEW_CHUNK -> {
                if (isServerAdmin() && Minecraft.getInstance().screen instanceof AdminScreen screen)
                    screen.receivePreview(msg);
            }
            case Wire.PUBLISHED -> {
                if (!publishing) return;
                publishing = false;
                PendingUpload pending = pendingUpload;
                pendingUpload = null;
                String scope = scopeKey(Minecraft.getInstance());
                if (pending != null && pending.profile.equals(self) && pending.scope.equals(scope)) {
                    ClientAvatarState state = selectionState(Minecraft.getInstance());
                    if (pending.relative.equals(state.relative(self))) {
                        state.publish(self, pending.scope, pending.relative, pending.fingerprint);
                    }
                }
                shared = true;
                sharedRevision++;
                AvatarManager.localUploaded = true;
                message(Messages.PUBLISHED);
            }
            case Wire.FAILED -> {
                publishing = false;
                pendingUpload = null;
                lastFailure = msg.value();
                message(failedMessageKey(msg.value()));
            }
            case Wire.BEGIN -> {
                if (blocked(owner) || owner.equals(Wire.NONE) || !knownPlayer(owner)) return;
                if (owner.equals(self) && !awaitingReload) return;
                int size = msg.value();
                if (size < 1 || size > Wire.MAX_AVATAR) return;
                Assembly old = INCOMING.remove(owner);
                if (old != null) INCOMING_BUDGET.releasePending(old.data.length);
                if (!INCOMING_BUDGET.reservePending(size)) return;
                INCOMING.put(owner, new Assembly(size));
            }
            case Wire.CHUNK_DATA -> {
                Assembly a = INCOMING.get(owner);
                if (a == null) return;
                if (!a.append(msg.value(), msg.bytes())) {
                    INCOMING.remove(owner);
                    INCOMING_BUDGET.releasePending(a.data.length);
                    return;
                }
                if (!a.complete()) return;
                INCOMING.remove(owner);
                net.minecraft.nbt.CompoundTag avatar;
                try {
                    avatar = AvatarBytes.decode(a.data);
                } finally {
                    INCOMING_BUDGET.releasePending(a.data.length);
                }
                if (avatar == null || !knownPlayer(owner)) return;
                DISPLAYED.add(owner);
                if (owner.equals(self) && awaitingReload) {
                    awaitingReload = false;
                    shared = false;
                    publishing = false;
                    pendingUpload = null;
                    AvatarManager.localUploaded = true;
                }
                AvatarManager.setAvatar(owner, avatar);
            }
            case Wire.REMOVE -> {
                Assembly pending = INCOMING.remove(owner);
                if (pending != null) INCOMING_BUDGET.releasePending(pending.data.length);
                if (owner.equals(self)) {
                    // Admin deletion also reaches the owner: drop shared state so auto-republish cannot resurrect it.
                    boolean wasShared = shared || publishing;
                    boolean wasReloading = awaitingReload;
                    awaitingReload = false;
                    forgetPublication();
                    shared = false;
                    publishing = false;
                    pendingUpload = null;
                    if (wasReloading) {
                        // No server copy exists; the avatar was already cleared by reloadFromServer.
                        AvatarManager.localUploaded = false;
                        return;
                    }
                    AvatarManager.localUploaded = false;
                    if (wasShared) message(Messages.REMOVED);
                }
                if (DISPLAYED.remove(owner)) AvatarManager.clearAvatars(owner);
            }
            case Wire.PING -> {
                if (msg.bytes().length > Wire.MAX_PING || !(owner.equals(self) ? shared : DISPLAYED.contains(owner))) return;
                var a = AvatarManager.getLoadedAvatar(owner);
                if (a != null && a.loaded) a.runPing(msg.value(), msg.bytes());
            }
            case Wire.ADMIN_LIST -> {
                if (!isServerAdmin()) return;
                int size = msg.value();
                if (size < 0 || size > Wire.MAX_AVATAR) return;
                String[] parts = new String(msg.bytes(), StandardCharsets.UTF_8).split("\n", 4);
                String hash = parts[0].trim();
                boolean denied = parts.length > 1 && "1".equals(parts[1].trim());
                String name = parts.length > 2 ? parts[2].trim() : "";
                String authors = parts.length > 3 ? parts[3].trim() : "";
                ADMIN_PUBLICATIONS.put(owner, new AdminEntry(owner, size, hash, denied, name, authors));
            }
            case Wire.ADMIN_REMOVE -> {
                ADMIN_PUBLICATIONS.remove(owner);
                adminStoredBytes = ADMIN_PUBLICATIONS.values().stream().mapToLong(AdminEntry::size).sum();
                adminBlobCount = (int) ADMIN_PUBLICATIONS.values().stream().map(AdminEntry::hash).distinct().count();
            }
            case Wire.ADMIN_END -> {
                adminListLoaded = true;
                try {
                    String[] parts = new String(msg.bytes(), StandardCharsets.UTF_8).trim().split(":");
                    if (parts.length == 3) {
                        adminStoredBytes = Long.parseLong(parts[0]);
                        adminBlobCount = Integer.parseInt(parts[1]);
                        adminPending = Integer.parseInt(parts[2]);
                    }
                } catch (RuntimeException ignored) {
                }
            }
            default -> {}
        }
    }

    private static String failedMessageKey(int reason) {
        return switch (reason) {
            case Wire.FAIL_FORMAT -> Messages.FAIL_FORMAT;
            case Wire.FAIL_RATE -> Messages.FAIL_RATE;
            case Wire.FAIL_SIZE -> Messages.FAIL_SIZE;
            case Wire.FAIL_PENDING -> Messages.FAIL_PENDING;
            case Wire.FAIL_MEMORY -> Messages.FAIL_MEMORY;
            case Wire.FAIL_TIMEOUT -> Messages.FAIL_TIMEOUT;
            default -> Messages.FAIL_UNKNOWN;
        };
    }

    private static boolean knownPlayer(UUID id) {
        var net = Minecraft.getInstance().getConnection();
        return net != null && net.getPlayerInfo(id) != null;
    }

    public static void publish(Avatar avatar) {
        if (isBlocked()) { message(Messages.BLOCK_TITLE); return; }
        var p = Minecraft.getInstance().player;
        if (!isReady() || p == null) { message(Messages.RELAY_DISABLED); return; }
        if (avatar == null || !avatar.owner.equals(p.getUUID()) || avatar.nbt == null || !avatar.loaded || avatar.scriptError) {
            message(Messages.SELECT_AVATAR);
            return;
        }
        if (publishing) { message(Messages.UPLOAD_IN_PROGRESS); return; }
        try {
            byte[] body = AvatarBytes.encode(avatar.nbt);
            if (AvatarBytes.decode(body) == null) {
                message(Messages.INVALID_AVATAR);
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            String scope = scopeKey(mc);
            String relative = selectionState(mc).relative(p.getUUID());
            String fingerprint = avatarFingerprint(avatar);
            pendingUpload = scope != null && relative != null && fingerprint != null
                    ? new PendingUpload(p.getUUID(), scope, relative, fingerprint) : null;
            publishing = true;
            PacketDistributor.sendToServer(new Wire(Wire.BEGIN, Wire.NONE, body.length, Wire.EMPTY));
            for (int i = 0; i < body.length; i += Wire.CHUNK) {
                PacketDistributor.sendToServer(new Wire(Wire.CHUNK_DATA, Wire.NONE, i,
                        Arrays.copyOfRange(body, i, Math.min(body.length, i + Wire.CHUNK))));
            }
        } catch (java.io.IOException | RuntimeException e) {
            publishing = false;
            pendingUpload = null;
            String detail = e.getMessage();
            message(Messages.PUBLISH_ERROR,
                    detail == null || detail.isBlank() ? e.getClass().getSimpleName() : detail);
        }
    }
    public static void dropShare() {
        forgetPublication();
        if (isReady()) PacketDistributor.sendToServer(Wire.control(Wire.REMOVE));
        shared = false;
        publishing = false;
        AvatarManager.localUploaded = false;
        message(Messages.REMOVED);
    }

    public static boolean routePing(int id, boolean sync, byte[] bytes) {
        if (!ownsRoute()) return false;
        Connection c = conn();
        if (!ready || !shared || bytes.length > Wire.MAX_PING) return true;
        byte[] copy = bytes.clone();
        Minecraft.getInstance().execute(() -> {
            if (conn() == c && isShared()) PacketDistributor.sendToServer(
                    new Wire(sync ? Wire.SYNC_PING : Wire.PING, Wire.NONE, id, copy));
        });
        return true;
    }

    @SubscribeEvent public static void commands(RegisterClientCommandsEvent event) {
        var root = net.minecraft.commands.Commands.literal("figuralocal");
        root.then(net.minecraft.commands.Commands.literal("publish").executes(c -> {
            var p = Minecraft.getInstance().player;
            publish(p == null ? null : AvatarManager.getLoadedAvatar(p.getUUID()));
            return 1;
        })).then(net.minecraft.commands.Commands.literal("clear").executes(c -> { dropShare(); return 1; }))
        .then(net.minecraft.commands.Commands.literal("off").executes(c -> {
            if (isReady()) PacketDistributor.sendToServer(Wire.control(Wire.OFF));
            paused = true;
            clear();
            return 1;
        })).then(net.minecraft.commands.Commands.literal("on").executes(c -> {
            if (paused) { paused = false; greeted = null; }
            return 1;
        }));
        event.getDispatcher().register(root);
    }
}


