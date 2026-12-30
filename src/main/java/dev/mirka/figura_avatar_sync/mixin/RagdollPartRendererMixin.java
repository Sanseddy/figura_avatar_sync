package dev.mirka.figura_avatar_sync.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.leo.sableplayerragdoll.block.entity.RagdollPartBlockEntity;
import dev.leo.sableplayerragdoll.neoforge.client.RagdollPartBlockEntityRenderer;
import dev.mirka.figura_avatar_sync.LimbRender;
import dev.mirka.figura_avatar_sync.CosmeticArmor;
import dev.mirka.figura_avatar_sync.RagdollScale;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import dev.mirka.figura_avatar_sync.AvatarSockets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = RagdollPartBlockEntityRenderer.class, remap = false)
abstract class RagdollPartRendererMixin {
    @Unique
    private static final ThreadLocal<PoseStack> figurasablecompat$anchor = new ThreadLocal<>();

    @WrapMethod(method = "render(Ldev/leo/sableplayerragdoll/block/entity/RagdollPartBlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V")
    private void figurasablecompat$captureUnpositioned(RagdollPartBlockEntity block, float delta,
            PoseStack stack, MultiBufferSource buffer, int light, int overlay, Operation<Void> original) {
        var before = figurasablecompat$anchor.get();
        float size = RagdollScale.resolve(block);
        PoseStack anchor = block.ragdollIdentity().owner() == null ? null
                : AvatarSockets.anchor(new AvatarSockets.Base(stack), block, size);
        figurasablecompat$anchor.set(anchor);
        // Keep detached parts centered on their own physics block.
        boolean fallback = anchor == null && size != 1f;
        if (fallback) {
            stack.pushPose();
            stack.translate(.5, .5, .5);
            stack.scale(size, size, size);
            stack.translate(-.5, -.5, -.5);
        }
        try {
            original.call(block, delta, stack, buffer, light, overlay);
        } finally {
            if (fallback) stack.popPose();
            if (before == null) figurasablecompat$anchor.remove();
            else figurasablecompat$anchor.set(before);
        }
    }

    @WrapMethod(method = "renderLayers")
    private void figurasablecompat$alignLayers(RagdollPartBlockEntity block, RagdollPartBlockEntity.BodyPart part,
            LivingEntity entity, PoseStack stack, MultiBufferSource buffers, int light, float delta, Operation<Void> original) {
        // Skin, avatar, armor, held items and cape must share the same joint transform.
        var anchored = figurasablecompat$anchor.get();
        original.call(block, part, entity, anchored == null ? stack : anchored, buffers, light, delta);
    }

    @WrapOperation(method = {"renderEntity", "renderLayers", "renderCape"}, at = @At(value = "INVOKE",
            target = "Ldev/leo/sableplayerragdoll/block/entity/RagdollPartBlockEntity;itemBySlot(Lnet/minecraft/world/entity/EquipmentSlot;)Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack figurasablecompat$cosmetics(RagdollPartBlockEntity block, EquipmentSlot slot, Operation<ItemStack> original) {
        var real = original.call(block, slot);
        return block.isCorpse() ? real : CosmeticArmor.visible(block.skinProfile().getId(), slot, real);
    }

    @Inject(method = "skin", at = @At("HEAD"), cancellable = true)
    private void figurasablecompat$useLivePlayerSkin(RagdollPartBlockEntity block,
                                                     CallbackInfoReturnable<PlayerSkin> callback) {
        var client = Minecraft.getInstance();
        if (block.isCorpse() || client.level == null || block.getLevel() != client.level) return;
        var id = block.skinProfile().getId();
        if (id != null && client.level.getPlayerByUUID(id) instanceof AbstractClientPlayer player) {
            callback.setReturnValue(player.getSkin());
        }
    }

    @WrapOperation(method = "renderLayers", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/model/PlayerModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;II)V",
            ordinal = 0, remap = false))
    private void figurasablecompat$renderAvatarLimb(PlayerModel<?> model, PoseStack stack,
            VertexConsumer vertices, int light, int overlay, Operation<Void> original,
            @Local(argsOnly = true) RagdollPartBlockEntity block,
            @Local(argsOnly = true) LivingEntity entity,
            @Local(argsOnly = true) MultiBufferSource buffers,
            @Local(argsOnly = true) float delta) {
        var owner = block.skinProfile().getId();
        if (owner == null || entity == null || (!block.isCorpse()
                && (!(entity instanceof AbstractClientPlayer player) || !owner.equals(player.getUUID())))) {
            original.call(model, stack, vertices, light, overlay);
            return;
        }
        var limb = LimbRender.prepare(owner, block.bodyPart());
        if (limb == null || !limb.hidesVanillaBase()) {
            original.call(model, stack, vertices, light, overlay);
        }
        // Render after the original call: Figura may switch buffers and invalidate its VertexConsumer.
        if (limb != null) {
            var anchored = figurasablecompat$anchor.get();
            limb.draw(entity, model, stack, buffers, light, overlay, delta, anchored != null);
        }
    }
}
