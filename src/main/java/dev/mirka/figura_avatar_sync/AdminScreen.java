package dev.mirka.figura_avatar_sync;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.avatar.AvatarManager;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.figuramc.figura.gui.screens.AbstractPanelScreen;
import org.figuramc.figura.gui.widgets.Button;
import org.figuramc.figura.gui.widgets.EntityPreview;
import org.figuramc.figura.gui.widgets.IconButton;
import org.figuramc.figura.utils.TextUtils;
import org.figuramc.figura.utils.ui.UIHelper;
import static dev.mirka.figura_avatar_sync.Messages.*;

public final class AdminScreen extends AbstractPanelScreen {
    public static final ResourceLocation ICONS = ResourceLocation.fromNamespaceAndPath(
            "figura_avatar_sync", "textures/gui/admin.png");
    private static final int TOP = 60, ROW = 26;
    private final List<Button> rows = new ArrayList<>();
    private List<RelayClient.AdminEntry> entries = List.of();
    private UUID selected;
    private int first, left, split, right, bottom;
    private boolean bySize;
    private EntityPreview preview;
    private final UUID previewId = UUID.randomUUID();
    private UUID previewOwner;
    private String previewHash;
    private PreviewPlayer model;
    private Avatar snapshot;
    private Assembly incoming;
    private long requestedAt;
    private boolean failed;
    private Button sort, clear, block, delete;
    private String pending;
    private long deadline;

    public AdminScreen(Screen parent) {
        super(parent, Component.translatable(ADMIN_MENU));
    }

    private Button icon(int x, int y, int index, String hint, Runnable action) {
        return addRenderableWidget(new IconButton(x, y, 24, 24, index * 20, 0, 20, ICONS,
                120, 20, Component.empty(), Component.translatable(hint), b -> action.run()));
    }

    @Override protected void init() {
        super.init();
        pending = null;
        rows.clear();
        left = Math.max(6, (width - 680) / 2);
        right = width - left;
        split = left + (right - left) * 46 / 100;
        bottom = height - 34;
        addRenderableOnly(this::drawPanel);
        icon(left, 32, 1, ADMIN_REFRESH, this::refresh);
        sort = addRenderableWidget(new Button(left + 27, 34, split - left - 31, 20,
                Component.translatable(ADMIN_SORT_NAME), null, b -> {
                    bySize = !bySize;
                    first = 0;
                    update();
                }));
        clear = icon(right - 24, 32, 4, ADMIN_CLEAR_ALL, () -> {
            if (confirm(ADMIN_CLEAR_ALL)) RelayClient.clearAllStored();
        });
        for (int i = 0; i < (bottom - TOP) / ROW; i++) {
            int row = i;
            rows.add(addRenderableWidget(new Button(left + 3, TOP + i * ROW + 2, split - left - 10, 22,
                    Component.empty(), null, b -> {
                        if (first + row >= entries.size()) return;
                        selected = entries.get(first + row).id();
                        pending = null;
                        update();
                    })));
        }
        int size = Math.min(214, Math.min(right - split - 10, bottom - TOP - 64));
        preview = addRenderableWidget(new FixedPreview((split + right - size) / 2, TOP + 3, size, this));
        block = addRenderableWidget(new Button(split + 3, bottom + 6, right - split - 30, 20,
                Component.empty(), null, b -> RelayClient.toggleBlockStored(selected)));
        delete = icon(right - 24, bottom + 4, 3, ADMIN_DELETE_STORED, () -> {
            if (selected != null && confirm(ADMIN_DELETE_STORED)) RelayClient.deleteStoredAvatar(selected);
        });
        addRenderableWidget(new Button(left, bottom + 6, split - left - 4, 20,
                Component.translatable("gui.done"), null, b -> onClose()));
        refresh();
    }

    // EntityPreview's only child in Figura 0.1.6 is the fullscreen toggle.
    private static final class FixedPreview extends EntityPreview {
        FixedPreview(int x, int y, int size, Screen screen) {
            super(x, y, size, size, size * .39f, -10, 20, null, screen);
            children.clear();
        }
    }

    private boolean confirm(String operation) {
        if (operation.equals(pending) && System.nanoTime() - deadline < 0) {
            pending = null;
            return true;
        }
        pending = operation;
        deadline = System.nanoTime() + 5_000_000_000L;
        return false;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public void removed() {
        clearPreview();
        super.removed();
    }

    void invalidatePreview(UUID id) {
        if (id.equals(previewOwner)) clearPreview();
    }

    private void clearPreview() {
        if (snapshot != null) snapshot.clean();
        snapshot = null;
        model = null;
        previewOwner = null;
        previewHash = null;
        incoming = null;
        failed = false;
        requestedAt = 0;
        if (preview != null) {
            preview.setEntity(null);
            preview.setVisible(false);
        }
    }

    private void useModel(Avatar avatar) {
        var info = minecraft.getConnection() == null ? null : minecraft.getConnection().getPlayerInfo(previewOwner);
        model = new PreviewPlayer(minecraft.level, previewId, avatar, info == null ? null : info.getSkin());
        preview.setEntity(model);
        preview.setVisible(true);
    }

    private void updatePreview(RelayClient.AdminEntry entry) {
        if (entry == null || minecraft.level == null || AvatarManager.panic || entry.size() == 0) {
            clearPreview();
            failed = entry != null;
            return;
        }
        if (!entry.id().equals(previewOwner) || !entry.hash().equals(previewHash)) {
            clearPreview();
            previewOwner = entry.id();
            previewHash = entry.hash();
        }
        if (model != null && snapshot != null) return;
        Avatar loaded = AvatarManager.getLoadedAvatar(entry.id());
        if (loaded != null && loaded.loaded && loaded.renderer != null
                && entry.hash().equals(RelayClient.avatarFingerprint(loaded))) {
            if (model == null || model.avatar() != loaded) useModel(loaded);
            incoming = null;
            requestedAt = 0;
            return;
        }
        model = null;
        preview.setVisible(false);
        if (failed) return;
        if (requestedAt == 0) {
            requestedAt = System.nanoTime();
            RelayClient.requestPreview(entry.id());
        } else if (System.nanoTime() - requestedAt >= Assembly.TIMEOUT_NANOS) {
            incoming = null;
            failed = true;
        }
    }

    void receivePreview(Wire msg) {
        if (model != null || failed || !msg.owner().equals(previewOwner) || minecraft.level == null) return;
        var entry = RelayClient.adminPublication(previewOwner);
        if (entry == null || !entry.hash().equals(previewHash)) return;
        if (msg.op() == Wire.PREVIEW_BEGIN) {
            if (msg.value() == entry.size() && msg.value() > 0 && msg.value() <= Wire.MAX_AVATAR)
                incoming = new Assembly(msg.value());
            return;
        }
        if (incoming == null) return;
        if (!incoming.append(msg.value(), msg.bytes())) {
            incoming = null;
            failed = true;
            return;
        }
        if (!incoming.complete()) return;
        var data = incoming.data;
        incoming = null;
        failed = true;
        var tag = AvatarBytes.decode(data);
        if (tag == null || !previewHash.equals(AvatarFingerprint.sha256(tag))) return;
        // Never run an offline or blocked author's Lua just to inspect their geometry.
        tag.remove("scripts");
        tag.remove("sounds");
        snapshot = new Avatar(previewId);
        snapshot.load(tag);
        if (!snapshot.loaded || snapshot.renderer == null) return;
        useModel(snapshot);
        failed = false;
    }

    @Override public void render(GuiGraphics g, int x, int y, float tick) {
        if (snapshot != null && model != null) snapshot.render(tick);
        super.render(g, x, y, tick);
    }

    private void refresh() {
        clearPreview();
        pending = null;
        RelayClient.requestAdminList();
        update();
    }

    @Override public void tick() {
        super.tick();
        if (!RelayClient.isServerAdmin()) { onClose(); return; }
        update();
    }

    private String name(RelayClient.AdminEntry entry) {
        var connection = minecraft.getConnection();
        var player = connection == null ? null : connection.getPlayerInfo(entry.id());
        if (player != null) return player.getProfile().getName();
        return entry.name().isBlank() ? entry.id().toString().substring(0, 8) : entry.name();
    }

    private void update() {
        var list = RelayClient.adminPublications();
        Comparator<RelayClient.AdminEntry> order = Comparator.comparing(this::name, String.CASE_INSENSITIVE_ORDER);
        if (bySize) order = Comparator.comparingInt(RelayClient.AdminEntry::size).reversed().thenComparing(order);
        list.sort(order.thenComparing(RelayClient.AdminEntry::id));
        entries = list;
        first = Math.clamp(first, 0, Math.max(0, list.size() - rows.size()));
        if (RelayClient.isAdminListLoaded() && RelayClient.adminPublication(selected) == null) {
            selected = list.isEmpty() ? null : list.get(first).id();
            pending = null;
        }
        var entry = RelayClient.adminPublication(selected);
        if (System.nanoTime() - deadline >= 0) pending = null;
        clear.setActive(list.stream().anyMatch(e -> e.size() > 0) && RelayClient.isAdminListLoaded());
        clear.setTooltip(Component.translatable(ADMIN_CLEAR_ALL.equals(pending) ? ADMIN_CLEAR_CONFIRM : ADMIN_CLEAR_ALL));
        delete.setTooltip(Component.translatable(ADMIN_DELETE_STORED.equals(pending)
                ? ADMIN_DELETE_CONFIRM : ADMIN_DELETE_STORED));
        sort.setMessage(Component.translatable(bySize ? ADMIN_SORT_SIZE : ADMIN_SORT_NAME));
        for (int i = 0; i < rows.size(); i++) {
            var button = rows.get(i);
            button.setVisible(first + i < list.size());
            if (!button.isVisible()) continue;
            var item = list.get(first + i);
            var label = Component.literal(name(item) + "  " + RelayClient.formatSize(item.size()))
                    .withColor(item.denied() ? 0xFF818D : item.id().equals(selected) ? 0x70F4DD : 0xFFFFFF);
            button.setMessage(TextUtils.trimToWidthEllipsis(font, label, button.getWidth() - 8, TextUtils.ELLIPSIS));
            button.setTooltip(Component.literal(name(item) + "\n" + item.id()));
        }
        for (var b : List.of(block, delete)) b.setVisible(entry != null);
        updatePreview(entry);
        delete.setVisible(entry != null && entry.size() > 0);
        if (entry == null) return;
        block.setMessage(Component.translatable(entry.denied() ? ADMIN_UNBLOCK_SHORT : ADMIN_BLOCK_SHORT));
        block.setTooltip(Component.translatable(entry.denied() ? ADMIN_UNBLOCK : ADMIN_BLOCK));
    }

    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (x >= left && x < split && y >= TOP && y < bottom && dy != 0) {
            first -= (int) Math.signum(dy);
            update();
            return true;
        }
        return super.mouseScrolled(x, y, dx, dy);
    }

    private void drawPanel(GuiGraphics g, int mx, int my, float delta) {
        UIHelper.blitSliced(g, left, TOP, split - left - 3, bottom - TOP, UIHelper.OUTLINE_FILL);
        UIHelper.blitSliced(g, split, TOP, right - split, bottom - TOP, UIHelper.OUTLINE_FILL);
        if (pending != null) {
            int x = right - 24, y = pending.equals(ADMIN_CLEAR_ALL) ? 32 : bottom + 4;
            g.renderOutline(x - 1, y - 1, 26, 26, 0xFFFF646E);
        }
        g.fill(left + 1, TOP + 1, split - 4, bottom - 1, 0xA0071116);
        g.fill(split + 1, TOP + 1, right - 1, bottom - 1, 0xA0071116);
        if (entries.isEmpty()) {
            UIHelper.renderScrollingText(g, Component.translatable(RelayClient.isAdminListLoaded()
                    ? ADMIN_EMPTY : ADMIN_LOADING), left + 5, TOP + 10, split - left - 13, 0xBBBBBB);
            return;
        }
        if (entries.size() > rows.size()) {
            int h = bottom - TOP - 4;
            int thumb = Math.max(6, h * rows.size() / entries.size());
            int y = TOP + 2 + first * (h - thumb) / (entries.size() - rows.size());
            g.fill(split - 7, y, split - 5, y + thumb, 0xFF60DECE);
        }
        var entry = RelayClient.adminPublication(selected);
        if (entry == null) return;
        int x = split + 6, w = right - x - 6, y = bottom - 57;
        int index = entries.indexOf(entry) - first;
        if (index >= 0 && index < rows.size())
            g.fill(left + 1, TOP + index * ROW + 3, left + 3, TOP + index * ROW + 23, 0xFF70F4DD);
        var online = minecraft.getConnection() != null && minecraft.getConnection().getPlayerInfo(selected) != null;
        var status = Component.literal((online ? name(entry) : entry.id().toString().substring(0, 8)) + " • ").append(Component.translatable(online ? ADMIN_ONLINE : ADMIN_OFFLINE));
        if (entry.denied()) status.append(" • ").append(Component.translatable(ADMIN_BLOCKED_STATE));
        UIHelper.renderScrollingText(g, status, split + 3, 40, right - split - 31, entry.denied() ? 0xFF818D : 0x70F4DD);
        if (!preview.isVisible()) {
            UIHelper.renderScrollingText(g, Component.translatable(failed ? PREVIEW_FAILED : ADMIN_LOADING),
                    x, (TOP + y) / 2 - 4, w, 0xDDDDDD);
        }
        g.fill(x, y - 5, right - 6, y - 4, 0x605CE4D5);
        UIHelper.renderScrollingText(g, Component.literal(entry.name() + " • " + RelayClient.formatSize(entry.size())), x, y, w, 0xFFFFFF);
        UIHelper.renderScrollingText(g, Component.literal(entry.authors()), x, y + 13, w, 0x70F4DD);
        UIHelper.renderScrollingText(g, Component.literal("UUID: " + selected), x, y + 26, w, 0xBBBBBB);
        UIHelper.renderScrollingText(g, Component.literal("Hash: " + entry.hash()), x, y + 39, w, 0xBBBBBB);
    }
}

