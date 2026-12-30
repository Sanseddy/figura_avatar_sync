package dev.mirka.figura_avatar_sync.mixin;

import dev.mirka.figura_avatar_sync.Messages;
import dev.mirka.figura_avatar_sync.RelayClient;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.figuramc.figura.FiguraMod;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.avatar.AvatarManager;
import org.figuramc.figura.backend2.NetworkStuff;
import org.figuramc.figura.gui.widgets.StatusWidget;
import org.figuramc.figura.utils.FiguraText;
import org.figuramc.figura.utils.MathUtils;
import org.figuramc.figura.utils.ui.UIHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * While the local relay is ready, the Wardrobe status indicators describe the
 * relay instead of the (unused) Figura cloud backend: size is measured against
 * the relay limit and the backend dot/tooltip report the relay as connected.
 * PlayerStatusWidget overrides both methods, so the Permissions screen is unaffected.
 */
@Mixin(value = StatusWidget.class, remap = false)
abstract class StatusWidgetMixin {
    @Shadow protected int status;
    @Shadow private Component disconnectedReason;
    @Mutable @Shadow protected int count;
    @Unique private boolean figuralocal$cloudExpanded;

    @Inject(method = "<init>(III)V", at = @At("RETURN"))
    private void figuralocal$fiveIndicators(int x, int y, int width, CallbackInfo ci) {
        if (((Object) this).getClass() == StatusWidget.class) this.count = RelayClient.isReady() ? 5 : 4;
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void figuralocal$relayStatus(CallbackInfo ci) {
        if (((Object) this).getClass() == StatusWidget.class) {
            boolean want = RelayClient.isReady();
            if (want != figuralocal$cloudExpanded) {
                figuralocal$cloudExpanded = want;
                StatusWidget self = (StatusWidget) (Object) this;
                int seg = self.getWidth() / (want ? 4 : 5);
                if (seg > 0) {
                    this.count = want ? 5 : 4;
                    self.setX(want ? self.getX() - seg : self.getX() + seg);
                    self.setWidth(want ? self.getWidth() + seg : self.getWidth() - seg);
                }
            }
        }
        if (!RelayClient.isReady()) return;
        Avatar avatar = AvatarManager.getAvatarForPlayer(FiguraMod.getLocalPlayerUUID());
        int limit = RelayClient.maxAvatarBytes();
        int size = avatar == null || avatar.nbt == null ? 0
                : (avatar.fileSize > limit ? 1 : (avatar.fileSize > limit * 0.75 ? 2 : 3));
        this.status = (this.status & ~3) | size;
        this.status = (this.status & ~(3 << 6)) | (3 << 6);
        this.disconnectedReason = null;
    }

    @Inject(method = "getStatusIcon", at = @At("RETURN"), cancellable = true)
    private void figuralocal$cloudIcon(int type, CallbackInfoReturnable<MutableComponent> cir) {
        if (type != 4 || !RelayClient.isReady()) return;
        int backend = Math.max(0, Math.min(3, NetworkStuff.backendStatus));
        // Trailing space shifts the wider cloud glyph left so its right margin matches the first indicator's left margin.
        cir.setReturnValue(Component.literal(String.valueOf(StatusWidget.STATUS_INDICATORS.charAt(backend)) + " ")
                .setStyle(Style.EMPTY.withFont(UIHelper.UI_FONT))
                .withStyle(StatusWidget.TEXT_COLORS.get(backend)));
    }

    @Inject(method = "getTooltipFor", at = @At("HEAD"), cancellable = true)
    private void figuralocal$cloudTooltipHead(int i, CallbackInfoReturnable<Component> cir) {
        // The stock method indexes STATUS_NAMES[i], which has only four entries.
        if (i == 4 && RelayClient.isReady() && ((Object) this).getClass() == StatusWidget.class) {
            cir.setReturnValue(figuralocal$cloudTooltip(NetworkStuff.backendStatus));
        }
    }

    @Inject(method = "getTooltipFor", at = @At("RETURN"), cancellable = true)
    private void figuralocal$relayTooltip(int i, CallbackInfoReturnable<Component> cir) {
        if (!RelayClient.isReady()) return;
        if (i == 3) {
            cir.setReturnValue(Component.translatable(Messages.STATUS_RELAY_CONNECTED));
        } else if (i == 0) {
            int color = this.status & 3;
            MutableComponent info = FiguraText.of("gui.status.size." + color,
                    MathUtils.asFileSize(RelayClient.maxAvatarBytes()));
            cir.setReturnValue(FiguraText.of("gui.status.size").append("\n• ").append(info)
                    .setStyle(StatusWidget.TEXT_COLORS.get(color)));
        }
    }

    private Component figuralocal$cloudTooltip(int backend) {
        int color = Math.max(0, Math.min(3, backend));
        MutableComponent text = FiguraText.of("gui.status.backend")
                .append("\n• ").append(FiguraText.of("gui.status.backend." + color))
                .setStyle(StatusWidget.TEXT_COLORS.get(color));
        String reason = NetworkStuff.disconnectedReason;
        if (backend == 1 && reason != null && !reason.isBlank()) {
            text.append("\n\n").append(FiguraText.of("gui.status.reason"))
                    .append("\n• ").append(Component.literal(reason));
        }
        return text;
    }
}
