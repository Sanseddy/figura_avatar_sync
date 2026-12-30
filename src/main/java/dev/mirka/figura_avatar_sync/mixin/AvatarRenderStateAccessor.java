package dev.mirka.figura_avatar_sync.mixin;

import org.figuramc.figura.model.rendering.AvatarRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = AvatarRenderer.class, remap = false)
public interface AvatarRenderStateAccessor {
    @Accessor("isRendering") boolean figurasablecompat$isRendering();
}
