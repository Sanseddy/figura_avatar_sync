package dev.mirka.figura_avatar_sync.mixin;

import dev.mirka.figura_avatar_sync.Messages;
import dev.mirka.figura_avatar_sync.RelayClient;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.figuramc.figura.FiguraMod;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.avatar.AvatarManager;
import org.figuramc.figura.avatar.local.LocalAvatarLoader;
import org.figuramc.figura.backend2.NetworkStuff;
import org.figuramc.figura.gui.screens.WardrobeScreen;
import org.figuramc.figura.gui.widgets.Button;
import org.figuramc.figura.gui.widgets.lists.AvatarList;
import org.figuramc.figura.utils.FiguraIdentifier;
import org.figuramc.figura.utils.FiguraText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=WardrobeScreen.class, remap=false)
abstract class WardrobeMixin {
    @Shadow private Button upload;
    @Shadow private Button delete;
    @Unique private Button figuralocal$cloudUpload;
    @Unique private Button figuralocal$cloudReload;
    @Unique private Button figuralocal$cloudDelete;
    @Unique private Button figuralocal$serverReload;
    @Unique private AbstractWidget figuralocal$separator;
    @Unique private int figuralocal$buttonBaseX;

    @Redirect(method="tick", at=@At(value="INVOKE", target="Lorg/figuramc/figura/backend2/NetworkStuff;canUpload()Z"))
    private boolean figuralocal$enableUpload() {
        return RelayClient.ownsRoute() ? RelayClient.isReady() : NetworkStuff.canUpload();
    }
    @Redirect(method="tick", at=@At(value="INVOKE", target="Lorg/figuramc/figura/backend2/NetworkStuff;isConnected()Z"))
    private boolean figuralocal$enableDelete() {
        return RelayClient.ownsRoute() ? RelayClient.isReady() : NetworkStuff.isConnected();
    }
    @Redirect(method="tick", at=@At(value="FIELD", target="Lorg/figuramc/figura/avatar/AvatarManager;localUploaded:Z", ordinal=0))
    private boolean figuralocal$canReplace() {
        return !RelayClient.ownsRoute() && AvatarManager.localUploaded;
    }
    @Redirect(method="tick", at=@At(value="FIELD", target="Lorg/figuramc/figura/avatar/AvatarManager;localUploaded:Z", ordinal=1))
    private boolean figuralocal$hasShared() {
        return RelayClient.ownsRoute() ? RelayClient.isShared() : AvatarManager.localUploaded;
    }

    @Inject(method="init", at=@At("TAIL"))
    private void figuralocal$addCloudButtons(CallbackInfo ci) {
        if (upload == null) return;
        figuralocal$buttonBaseX = upload.getX();
        figuralocal$serverReload = figuralocal$findReloadButton();
        if (figuralocal$serverReload != null) {
            ButtonAccessorMixin accessor = (ButtonAccessorMixin) (Object) figuralocal$serverReload;
            var originalReload = accessor.figuralocal$getOnPress();
            accessor.figuralocal$setOnPress(btn -> {
                if (!RelayClient.ownsRoute()) originalReload.onPress(btn);
                else RelayClient.reloadFromServer();
            });
        }
        int x = upload.getX() + 108;
        int y = upload.getY();
        figuralocal$cloudUpload = new Button(x, y, 24, 24, 0, 0, 24,
                new FiguraIdentifier("textures/gui/upload.png"), 72, 24,
                Component.translatable(Messages.TOOLTIP_CLOUD_UPLOAD),
                btn -> {
                    Avatar avatar = AvatarManager.getAvatarForPlayer(FiguraMod.getLocalPlayerUUID());
                    if (avatar == null) return;
                    boolean previous = RelayClient.beginCloudBypass();
                    try {
                        if (!NetworkStuff.isConnected()) NetworkStuff.reAuth();
                        NetworkStuff.uploadAvatar(avatar);
                    } finally {
                        RelayClient.endCloudBypass(previous);
                    }
                });
        figuralocal$cloudReload = new Button(x + 36, y, 24, 24, 0, 0, 24,
                new FiguraIdentifier("textures/gui/reload.png"), 72, 24,
                Component.translatable(Messages.TOOLTIP_CLOUD_RELOAD),
                btn -> {
                    var self = FiguraMod.getLocalPlayerUUID();
                    RelayClient.clearRelayDisplay(self);
                    AvatarManager.clearAvatars(self);
                    RelayClient.pushAutomaticLocalLoad();
                    try {
                        LocalAvatarLoader.loadAvatar(null, null);
                    } catch (Exception ignored) {
                    } finally {
                        RelayClient.popAutomaticLocalLoad();
                    }
                    AvatarManager.localUploaded = true;
                    AvatarList.selectedEntry = null;
                    boolean previous = RelayClient.beginCloudBypass();
                    try {
                        NetworkStuff.auth();
                    } finally {
                        RelayClient.endCloudBypass(previous);
                    }
                });
        figuralocal$cloudDelete = new Button(x + 72, y, 24, 24, 0, 0, 24,
                new FiguraIdentifier("textures/gui/delete.png"), 72, 24,
                Component.translatable(Messages.TOOLTIP_CLOUD_DELETE),
                btn -> {
                    boolean previous = RelayClient.beginCloudBypass();
                    try {
                        if (!NetworkStuff.isConnected()) NetworkStuff.reAuth();
                        NetworkStuff.deleteAvatar(null);
                    } finally {
                        RelayClient.endCloudBypass(previous);
                    }
                });
        figuralocal$separator = new AbstractWidget(upload.getX() + 102, y + 2, 1, 20, Component.empty()) {
            @Override
            protected void renderWidget(GuiGraphics gui, int mouseX, int mouseY, float delta) {
                gui.fill(this.getX(), this.getY(), this.getX() + 1, this.getY() + this.height, 0xFF555566);
            }

            @Override
            protected void updateWidgetNarration(NarrationElementOutput output) {
            }
        };
        figuralocal$cloudUpload.setVisible(false);
        figuralocal$cloudReload.setVisible(false);
        figuralocal$cloudDelete.setVisible(false);
        figuralocal$separator.visible = false;
        try {
            var add = Screen.class.getDeclaredMethod("addRenderableWidget", GuiEventListener.class);
            add.setAccessible(true);
            add.invoke(this, figuralocal$cloudUpload);
            add.invoke(this, figuralocal$cloudReload);
            add.invoke(this, figuralocal$cloudDelete);
            add.invoke(this, figuralocal$separator);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not add Figura Cloud buttons to the Wardrobe", e);
        }
        figuralocal$layoutButtons(RelayClient.ownsRoute());
    }

    @Inject(method="tick", at=@At("TAIL"))
    private void figuralocal$honestTooltips(CallbackInfo ci) {
        boolean relay = RelayClient.ownsRoute();
        figuralocal$layoutButtons(relay);
        if (figuralocal$cloudUpload != null) {
            figuralocal$cloudUpload.setVisible(relay);
            Avatar avatar = AvatarManager.getAvatarForPlayer(FiguraMod.getLocalPlayerUUID());
            boolean canCloud = avatar != null && avatar.nbt != null && avatar.loaded && !avatar.scriptError;
            figuralocal$cloudUpload.setActive(relay && !RelayClient.isBlocked() && canCloud);
            figuralocal$cloudUpload.setTooltip(Component.translatable(Messages.TOOLTIP_CLOUD_UPLOAD));
        }
        if (figuralocal$cloudReload != null) {
            figuralocal$cloudReload.setVisible(relay);
            figuralocal$cloudReload.setActive(relay && !RelayClient.isBlocked() && NetworkStuff.isConnected());
            figuralocal$cloudReload.setTooltip(Component.translatable(Messages.TOOLTIP_CLOUD_RELOAD));
        }
        if (figuralocal$cloudDelete != null) {
            figuralocal$cloudDelete.setVisible(relay);
            figuralocal$cloudDelete.setActive(relay && NetworkStuff.isConnected());
            figuralocal$cloudDelete.setTooltip(Component.translatable(Messages.TOOLTIP_CLOUD_DELETE));
        }
        if (figuralocal$serverReload != null) {
            figuralocal$serverReload.setTooltip(relay
                    ? Component.translatable(Messages.TOOLTIP_RELOAD_SERVER)
                    : FiguraText.of("gui.wardrobe.reload.tooltip"));
            if (relay) figuralocal$serverReload.setActive(RelayClient.isReady() && !RelayClient.isBlocked());
        }
        if (figuralocal$separator != null) figuralocal$separator.visible = relay;
        if (!RelayClient.isReady()) return;
        if (upload != null) {
            Avatar own = AvatarManager.getAvatarForPlayer(FiguraMod.getLocalPlayerUUID());
            String reason = null;
            if (RelayClient.isBlocked()) reason = Messages.BLOCK_TITLE;
            else if (RelayClient.isPublishing()) reason = Messages.TOOLTIP_UPLOAD_IN_PROGRESS;
            else if (own == null || own.nbt == null) reason = Messages.TOOLTIP_UPLOAD_NO_AVATAR;
            else if (!own.loaded) reason = Messages.TOOLTIP_UPLOAD_LOADING;
            else if (own.scriptError) reason = Messages.TOOLTIP_UPLOAD_ERROR;
            upload.setActive(reason == null);
            upload.setTooltip(reason == null
                    ? Component.translatable(Messages.TOOLTIP_UPLOAD)
                    : figuralocal$withReason(Component.translatable(Messages.TOOLTIP_UPLOAD), reason));
        }
        if (delete != null) {
            boolean shared = RelayClient.isShared();
            delete.setActive(shared);
            delete.setTooltip(shared
                    ? Component.translatable(Messages.TOOLTIP_DELETE)
                    : figuralocal$withReason(Component.translatable(Messages.TOOLTIP_DELETE), Messages.TOOLTIP_DELETE_NONE));
        }
    }

    /**
     * Figura's stock trio is centred on its own; with the three cloud buttons added
     * the whole six-button group is shifted left so the group stays centred.
     */
    @Unique
    private void figuralocal$layoutButtons(boolean relay) {
        if (upload == null || figuralocal$buttonBaseX == 0) return;
        int base = figuralocal$buttonBaseX;
        int shift = relay ? -54 : 0;
        upload.setX(base + shift);
        if (figuralocal$serverReload != null) figuralocal$serverReload.setX(base + 36 + shift);
        if (delete != null) delete.setX(base + 72 + shift);
        if (figuralocal$separator != null) figuralocal$separator.setX(base + 48);
        if (figuralocal$cloudUpload != null) figuralocal$cloudUpload.setX(base + 54);
        if (figuralocal$cloudReload != null) figuralocal$cloudReload.setX(base + 90);
        if (figuralocal$cloudDelete != null) figuralocal$cloudDelete.setX(base + 126);
    }

    @Unique
    private Button figuralocal$findReloadButton() {
        for (var widget : ((WardrobeScreen) (Object) this).renderables()) {
            if (widget instanceof Button button && button.tooltip() != null
                    && button.tooltip().getContents() instanceof TranslatableContents text
                    && "figura.gui.wardrobe.reload.tooltip".equals(text.getKey())) {
                return button;
            }
        }
        return null;
    }

    @Unique
    private MutableComponent figuralocal$withReason(MutableComponent base, String reasonKey) {
        return base.append("\n").append(Component.translatable(reasonKey).withStyle(ChatFormatting.RED));
    }
}
