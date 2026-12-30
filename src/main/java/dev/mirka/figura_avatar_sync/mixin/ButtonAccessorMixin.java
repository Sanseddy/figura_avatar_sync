package dev.mirka.figura_avatar_sync.mixin;

import net.minecraft.client.gui.components.Button;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Replaces the press action of Figura's stock reload button on relay servers. */
@Mixin(Button.class)
interface ButtonAccessorMixin {
    @Accessor("onPress")
    Button.OnPress figuralocal$getOnPress();

    @Mutable
    @Accessor("onPress")
    void figuralocal$setOnPress(Button.OnPress onPress);
}
