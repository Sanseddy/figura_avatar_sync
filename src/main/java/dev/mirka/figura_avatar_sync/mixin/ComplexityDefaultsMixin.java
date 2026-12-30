package dev.mirka.figura_avatar_sync.mixin;

import dev.mirka.figura_avatar_sync.LimbBudget;
import org.figuramc.figura.permissions.Permissions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(value = Permissions.class, remap = false)
abstract class ComplexityDefaultsMixin {
    // Change the slider range and inherited defaults together. Preserve BLOCKED and LOW.
    @ModifyArgs(method = "<clinit>", at = @At(value = "INVOKE",
            target = "Lorg/figuramc/figura/permissions/Permissions;<init>(Ljava/lang/String;Ljava/lang/Integer;Ljava/lang/Integer;IIIII)V"))
    private static void sync$complexityDefaults(Args args) {
        if (!"COMPLEXITY".equals(args.get(0))) return;
        args.set(2, LimbBudget.LIMIT);
        args.set(5, LimbBudget.LIMIT);
        args.set(6, LimbBudget.LIMIT);
        args.set(7, LimbBudget.LIMIT);
    }
}
