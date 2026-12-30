package dev.mirka.figura_avatar_sync.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mirka.figura_avatar_sync.AvatarSockets;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "dev.leo.sableplayerragdoll.neoforge.client.RagdollCameraHelper", remap = false)
abstract class RagdollCameraMixin {
    @WrapOperation(method = "firstPersonHeadAnchor", require = 0, at = @At(value = "INVOKE",
            target = "Ldev/ryanhcode/sable/companion/math/Pose3dc;transformPosition(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;"))
    private static Vec3 sync$eyes(Pose3dc pose, Vec3 point, Operation<Vec3> original) {
        var player = Minecraft.getInstance().player;
        float size = player == null ? 1f : player.getScale();
        if (size == 1f) return original.call(pose, point);
        // Sable 0.8.1 places eyes at 1.07 and .25 forward, relative to the neck at .83.
        Vec3 eyes = point.add(0, .24 * (size - 1), .25 * (size - 1));
        return original.call(pose, eyes).add(0, AvatarSockets.supportShift(pose, size), 0);
    }
}
