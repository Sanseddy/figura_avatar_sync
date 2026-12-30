package dev.mirka.figura_avatar_sync.mixin;

import com.mojang.logging.LogUtils;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import dev.mirka.figura_avatar_sync.VoiceSample;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.avatar.AvatarManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.knownsh.figurasvc.svc.SVCPlugin", remap = false)
abstract class FiguraSVCSoundCompatMixin {
    @Unique private final AtomicInteger sync$queued = new AtomicInteger();

    @Shadow private void onLocalPlayerReceive(ClientReceiveSoundEvent event) { throw new AssertionError(); }

    // Keep host microphone processing synchronous: FiguraSVC can modify outgoing PCM.
    // Its Lua calls must never reset the shared tick/render counters mid-limb.
    @ModifyArg(method = {"onLocalPlayerReceive", "onLocalPlayerSpeak", "onLocalPlayerSpeakLegacy"},
            at = @At(value = "INVOKE", target = "Lorg/figuramc/figura/avatar/Avatar;run(Ljava/lang/Object;Lorg/figuramc/figura/avatar/Avatar$Instructions;[Ljava/lang/Object;)Lorg/luaj/vm2/Varargs;"),
            index = 1, require = 0)
    private static Avatar.Instructions sync$voiceBudget(Avatar.Instructions shared) {
        return new Avatar.Instructions(shared.max);
    }

    // Simple Voice Chat 2.6 dispatches entity audio by exact event type. Its channel
    // UUID can differ from the player UUID used by Figura.
    @Inject(method = "registerEvents", at = @At("RETURN"))
    private void sync$registerEntitySound(EventRegistration registration, CallbackInfo ci) {
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, event -> {
            var client = Minecraft.getInstance();
            var level = client == null ? null : client.level;
            if (level == null || event.getRawAudio() == null || event.getRawAudio().length == 0) return;
            if (sync$queued.incrementAndGet() > 64) {
                sync$queued.decrementAndGet();
                return;
            }
            var entity = event.getEntityId();
            var channel = event.getId();
            var sample = new VoiceSample(entity != null ? entity : channel, event);
            client.execute(() -> {
                try {
                    if (client.level != level || sample.getId() == null
                            || level.getPlayerByUUID(sample.getId()) == null) return;
                    var avatar = AvatarManager.getLoadedAvatar(sample.getId());
                    if (avatar != null && avatar.loaded && avatar.luaRuntime != null) onLocalPlayerReceive(sample);
                } catch (RuntimeException e) {
                    LogUtils.getLogger().warn("FiguraSVC entity sound handler failed", e);
                } finally {
                    sync$queued.decrementAndGet();
                }
            });
        });
        LogUtils.getLogger().info("FiguraSVC entity sound integration ready");
    }
}
