package dev.mirka.figura_avatar_sync.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.mirka.figura_avatar_sync.RelayClient;
import org.figuramc.figura.avatar.local.LocalAvatarLoader;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value=LocalAvatarLoader.class, remap=false)
abstract class LocalAvatarLoaderMixin {
    @WrapMethod(method="tick")
    private static void figuralocal$watchReloadKeepsPublication(Operation<Void> original) {
        // A file-watcher reload of the currently selected avatar is not a new Wardrobe selection.
        RelayClient.pushAutomaticLocalLoad();
        try {
            original.call();
        } finally {
            RelayClient.popAutomaticLocalLoad();
        }
    }
}
