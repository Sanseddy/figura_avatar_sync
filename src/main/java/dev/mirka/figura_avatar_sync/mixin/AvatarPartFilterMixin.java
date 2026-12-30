package dev.mirka.figura_avatar_sync.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.mirka.figura_avatar_sync.LimbRender;
import org.figuramc.figura.model.ParentType;
import org.figuramc.figura.model.rendering.ImmediateAvatarRenderer;
import org.figuramc.figura.model.rendering.PartFilterScheme;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = ImmediateAvatarRenderer.class, remap = false)
abstract class AvatarPartFilterMixin {
    @WrapOperation(method = "renderPart", at = @At(value = "INVOKE",
            target = "Lorg/figuramc/figura/model/rendering/PartFilterScheme;test(Lorg/figuramc/figura/model/ParentType;Z)Ljava/lang/Boolean;"))
    private Boolean figurasablecompat$limbOnly(PartFilterScheme filter, ParentType part,
                                             boolean inherited, Operation<Boolean> original) {
        ParentType limb = LimbRender.activeLimb(this);
        if (limb == null) return original.call(filter, part, inherited);
        if (part.isSeparate || part.isPivot) return null;
        if (part == ParentType.Head || part == ParentType.Body
                || part == ParentType.LeftArm || part == ParentType.RightArm
                || part == ParentType.LeftLeg || part == ParentType.RightLeg) {
            return part == limb;
        }
        return inherited;
    }
}
