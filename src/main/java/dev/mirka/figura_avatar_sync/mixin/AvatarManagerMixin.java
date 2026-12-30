package dev.mirka.figura_avatar_sync.mixin;

import java.nio.file.Path;
import java.util.UUID;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.mirka.figura_avatar_sync.RelayClient;
import org.figuramc.figura.avatar.AvatarManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=AvatarManager.class, remap=false)
abstract class AvatarManagerMixin {
    @WrapMethod(method="reloadAvatar")
    private static void figuralocal$reloadKeepsPublication(UUID id, Operation<Void> original) {
        // Reloading the current avatar (file watcher, /figura reload, config change) is not a new selection.
        RelayClient.pushAutomaticLocalLoad();
        try {
            original.call(id);
        } finally {
            RelayClient.popAutomaticLocalLoad();
        }
    }

    @Inject(method={"getAvatarForPlayer", "getLoadedAvatar"}, at=@At("HEAD"), cancellable=true)
    private static void sync$hideBlocked(UUID id, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<org.figuramc.figura.avatar.Avatar> ci) {
        if (RelayClient.hidden(id)) ci.setReturnValue(null);
    }

    @Inject(method="getAvatar", at=@At("HEAD"), cancellable=true)
    private static void sync$preview(net.minecraft.world.entity.Entity entity,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<org.figuramc.figura.avatar.Avatar> ci) {
        if (entity instanceof dev.mirka.figura_avatar_sync.PreviewPlayer preview)
            ci.setReturnValue(preview.avatar());
    }

    @Inject(method="loadLocalAvatar", at=@At("HEAD"), cancellable=true)
    private static void figuralocal$localOnly(Path path, CallbackInfo ci) {
        if (RelayClient.interceptSelection(path)) { ci.cancel(); return; }
        // Automatic restore/reload must not count as a user selection or withdraw a publication.
        if (RelayClient.isRestoringSelection() || RelayClient.isAutomaticLocalLoad()) return;
        // Selecting a local avatar (or unselecting) withdraws its server publication until the player explicitly uploads again.
        if (RelayClient.ownsRoute()) RelayClient.onLocalAvatarSelected(path);
    }
    @Inject(method="fetchBackend", at=@At("HEAD"), cancellable=true)
    private static void figuralocal$keepScope(UUID ignored, CallbackInfo ci) {
        // A relay avatar already loaded for this player must not be overwritten by a cloud
        // lookup. Players without one keep Figura's normal backend fallback, exactly as
        // in vanilla Figura. The volatile/concurrent checks keep this safe when FiguraSVC
        // looks up a speaking player from its voice audio thread.
        if (RelayClient.blocked(ignored) || RelayClient.hasRelayAvatar(ignored)) ci.cancel();
    }
}
