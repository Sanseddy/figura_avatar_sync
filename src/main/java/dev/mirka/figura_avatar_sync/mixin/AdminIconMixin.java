package dev.mirka.figura_avatar_sync.mixin;

import dev.mirka.figura_avatar_sync.AdminScreen;
import dev.mirka.figura_avatar_sync.Messages;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(targets = "org.figuramc.figura.gui.widgets.PanelSelectorWidget$PanelButton", remap = false)
abstract class AdminIconMixin {
    @ModifyArgs(method = "<init>", at = @At(value = "INVOKE",
            target = "Lorg/figuramc/figura/gui/widgets/IconButton;<init>(IIIIIIILnet/minecraft/resources/ResourceLocation;IILnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/Component;Lnet/minecraft/client/gui/components/Button$OnPress;)V"))
    private static void sync$adminIcon(Args args) {
        if (Component.translatable(Messages.ADMIN_MENU).equals(args.get(10))) {
            args.set(4, 0);
            args.set(7, AdminScreen.ICONS);
            args.set(8, 120);
        }
    }
}
