package dev.mirka.figura_avatar_sync.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.mirka.figura_avatar_sync.LimbBudget;
import org.figuramc.figura.permissions.PermissionPack.PlayerPermissionPack;
import org.figuramc.figura.permissions.Permissions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = PlayerPermissionPack.class, remap = false)
abstract class PlayerComplexityMixin {
    // Existing profiles may have an explicit infinity override.
    @ModifyReturnValue(method = "get", at = @At("RETURN"))
    private int sync$capGeometry(int value, Permissions permission) {
        return permission == Permissions.COMPLEXITY ? Math.min(value, LimbBudget.LIMIT) : value;
    }
}
