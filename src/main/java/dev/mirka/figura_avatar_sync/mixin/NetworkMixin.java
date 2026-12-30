package dev.mirka.figura_avatar_sync.mixin;
import dev.mirka.figura_avatar_sync.RelayClient;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.backend2.NetworkStuff;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=NetworkStuff.class, remap=false)
abstract class NetworkMixin {
    @Inject(method="uploadAvatar", at=@At("HEAD"), cancellable=true)
    private static void figuralocal$publish(Avatar avatar, CallbackInfo ci) {
        if (RelayClient.isBlocked()) { ci.cancel(); return; }
        if (RelayClient.isCloudBypass()) return;
        if (RelayClient.ownsRoute()) { ci.cancel(); RelayClient.publish(avatar); }
    }
    @Inject(method="deleteAvatar", at=@At("HEAD"), cancellable=true)
    private static void figuralocal$clear(String ignored, CallbackInfo ci) {
        if (RelayClient.isCloudBypass()) return;
        if (RelayClient.ownsRoute()) { ci.cancel(); RelayClient.dropShare(); }
    }
    @Inject(method="sendPing", at=@At("HEAD"), cancellable=true)
    private static void figuralocal$ping(int id, boolean sync, byte[] data, CallbackInfo ci) {
        if (RelayClient.routePing(id, sync, data)) ci.cancel();
    }
    @Inject(method="auth", at=@At("HEAD"), cancellable=true)
    private static void figuralocal$noCloudAuth(CallbackInfo ci) {
        if (RelayClient.isCloudBypass()) return;
        if (RelayClient.ownsRoute()) ci.cancel();
    }
    @Inject(method="reAuth", at=@At("HEAD"), cancellable=true)
    private static void figuralocal$noCloudReAuth(CallbackInfo ci) {
        if (RelayClient.isCloudBypass()) return;
        if (RelayClient.ownsRoute()) ci.cancel();
    }
}
