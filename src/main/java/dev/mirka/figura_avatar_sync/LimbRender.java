package dev.mirka.figura_avatar_sync;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.leo.sableplayerragdoll.block.entity.RagdollPartBlockEntity.BodyPart;
import dev.mirka.figura_avatar_sync.mixin.AvatarRenderStateAccessor;
import java.util.UUID;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.LivingEntity;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.avatar.AvatarManager;
import org.figuramc.figura.math.matrix.FiguraMat3;
import org.figuramc.figura.math.matrix.FiguraMat4;
import org.figuramc.figura.model.ParentType;
import org.figuramc.figura.model.VanillaModelData;
import org.figuramc.figura.model.rendering.AvatarRenderer;
import org.figuramc.figura.model.rendering.EntityRenderMode;
import org.figuramc.figura.model.rendering.ImmediateAvatarRenderer;
import org.figuramc.figura.model.rendering.PartFilterScheme;
import org.figuramc.figura.permissions.Permissions;

/** Render-thread-local scope. It never requests avatars from the network. */
public record LimbRender(Avatar avatar, ParentType limb) {
    private static final ThreadLocal<LimbRender> ACTIVE = new ThreadLocal<>();
    private static final ThreadLocal<VanillaModelData> MODEL_DATA = ThreadLocal.withInitial(VanillaModelData::new);
    private static final ParentType[] BODY = {ParentType.Head, ParentType.Body, ParentType.LeftArm,
            ParentType.RightArm, ParentType.LeftLeg, ParentType.RightLeg};

    public static ParentType activeLimb(Object renderer) {
        LimbRender active = ACTIVE.get();
        return active == null || active.avatar.renderer != renderer ? null : active.limb;
    }

    public static LimbRender prepare(UUID owner, BodyPart part) {
        if (ACTIVE.get() != null || owner == null || part == null) return null;
        Avatar avatar = AvatarManager.getLoadedAvatar(owner);
        if (avatar == null || !avatar.loaded
                || RelayClient.LIMB_BUDGET.remaining(avatar, avatar.permissions.get(Permissions.COMPLEXITY)) <= 0
                || !(avatar.renderer instanceof ImmediateAvatarRenderer renderer)
                || renderer.root == null || ((AvatarRenderStateAccessor) renderer).figurasablecompat$isRendering()) {
            return null;
        }
        ParentType parent = switch (part) {
            case HEAD -> ParentType.Head;
            case TORSO -> ParentType.Body;
            case LEFT_ARM -> ParentType.LeftArm;
            case RIGHT_ARM -> ParentType.RightArm;
            case LEFT_LEG -> ParentType.LeftLeg;
            case RIGHT_LEG -> ParentType.RightLeg;
        };
        return new LimbRender(avatar, parent);
    }

    public boolean hidesVanillaBase() {
        var runtime = avatar.luaRuntime;
        if (runtime == null || avatar.permissions.get(Permissions.VANILLA_MODEL_EDIT) != 1) return false;
        var model = runtime.vanilla_model;
        boolean main = switch (limb) {
            case Head -> model.HEAD.checkVisible();
            case Body -> model.BODY.checkVisible();
            case LeftArm -> model.LEFT_ARM.checkVisible();
            case RightArm -> model.RIGHT_ARM.checkVisible();
            case LeftLeg -> model.LEFT_LEG.checkVisible();
            case RightLeg -> model.RIGHT_LEG.checkVisible();
            default -> true;
        };
        boolean outer = switch (limb) {
            case Head -> model.HAT.checkVisible();
            case Body -> model.JACKET.checkVisible();
            case LeftArm -> model.LEFT_SLEEVE.checkVisible();
            case RightArm -> model.RIGHT_SLEEVE.checkVisible();
            case LeftLeg -> model.LEFT_PANTS.checkVisible();
            case RightLeg -> model.RIGHT_PANTS.checkVisible();
            default -> true;
        };
        return !main && !outer;
    }

    public void draw(LivingEntity entity, PlayerModel<?> model, PoseStack stack,
                     MultiBufferSource buffers, int light, int overlay, float delta, boolean neutralRig) {
        AvatarRenderer renderer = avatar.renderer;
        if (renderer == null || ACTIVE.get() != null) return;
        VanillaModelData data = MODEL_DATA.get();
        for (ParentType part : BODY) {
            if (!neutralRig) {
                data.update(part, model);
            } else {
                // The physics socket supplies attachment and rotation, not the walking model.
                var d = data.partMap.get(part);
                d.pos.set(part.offset);
                d.rot.set(0, 0, 0);
                d.scale.set(1, 1, 1);
                d.visible = true;
            }
        }
        var previousData = renderer.vanillaModelData;
        var previousPos = renderer.posMat;
        var previousNormal = renderer.normalMat;
        var previousEntity = renderer.entity;
        var previousBuffer = renderer.bufferSource;
        var previousScheme = renderer.currentFilterScheme;
        var previousMode = avatar.renderMode;
        float oldYaw = renderer.yaw, oldDelta = renderer.tickDelta, oldAlpha = renderer.alpha;
        int oldLight = renderer.light, oldOverlay = renderer.overlay;
        boolean oldTranslucent = renderer.translucent, oldGlowing = renderer.glowing;
        boolean oldMatrices = renderer.allowMatrixUpdate, oldTransforms = renderer.allowHiddenTransforms;
        boolean oldPivots = renderer.allowPivotParts, oldLightSampling = renderer.updateLight;
        boolean oldVisibility = renderer.ignoreVanillaVisibility, oldInterception = renderer.interceptRendersIntoFigura;
        boolean oldIris = renderer.doIrisEmissiveFix, oldOffsets = renderer.offsetRenderLayers;

        ACTIVE.set(this);
        boolean pushed = false;
        try {
            stack.pushPose();
            pushed = true;
            // Sable has already centered and rotated the vanilla model at the physics limb.
            // Apply the same model-to-avatar origin correction that Figura usually gets from LivingEntityRenderer.
            // A socket uses vanilla model coordinates (head origin at y=0).
            // Figura's root render already converts its foot-based coordinates by +1.5.
            // Subtracting that offset again rotated each limb around a point at its feet.
            stack.translate(0.0, neutralRig ? -0.001 : -1.501, 0.0);
            renderer.vanillaModelData = data;
            renderer.posMat = FiguraMat4.of();
            renderer.normalMat = FiguraMat3.of();
            renderer.entity = entity;
            renderer.yaw = 0;
            renderer.allowMatrixUpdate = false;
            renderer.allowHiddenTransforms = true;
            renderer.allowPivotParts = false;
            renderer.updateLight = false;
            renderer.ignoreVanillaVisibility = true;
            renderer.interceptRendersIntoFigura = false;
            avatar.renderMode = EntityRenderMode.RENDER;
            // A limb draw is a real avatar render: without this, global events.render /
            // post_render never fire while ragdolled, so animations driven from them
            // (including FiguraSVC microphone mouth/ear movement) stay frozen.
            boolean renderEvents = RelayClient.LIMB_EVENTS.claim(avatar);
            if (renderEvents) avatar.renderEvent(delta, FiguraMat4.of());
            // PIVOTS starts with false and does not have a separate-root pass; our scoped
            // predicate replaces it. MODEL starts true, assigning unbound model geometry to the torso.
            renderer.setupRenderer(limb == ParentType.Body ? PartFilterScheme.MODEL : PartFilterScheme.PIVOTS,
                    buffers, stack, delta, light, 1f, overlay, false, false);
            // Figura reads remaining directly. A normal player render or GUI preview must
            // neither starve the doll nor receive extra budget from the Sable pass.
            int saved = avatar.complexity.remaining;
            int available = RelayClient.LIMB_BUDGET.remaining(avatar, avatar.permissions.get(Permissions.COMPLEXITY));
            try {
                avatar.complexity.remaining = available;
                RelayClient.LIMB_BUDGET.charge(avatar, renderer.render());
            } finally {
                avatar.complexity.remaining = saved;
            }
            if (renderEvents) avatar.postRenderEvent(delta, FiguraMat4.of());
        } finally {
            ACTIVE.remove();
            if (pushed) stack.popPose();
            renderer.vanillaModelData = previousData;
            renderer.posMat = previousPos;
            renderer.normalMat = previousNormal;
            renderer.entity = previousEntity;
            renderer.bufferSource = previousBuffer;
            renderer.currentFilterScheme = previousScheme;
            avatar.renderMode = previousMode;
            renderer.yaw = oldYaw;
            renderer.tickDelta = oldDelta;
            renderer.alpha = oldAlpha;
            renderer.light = oldLight;
            renderer.overlay = oldOverlay;
            renderer.translucent = oldTranslucent;
            renderer.glowing = oldGlowing;
            renderer.allowMatrixUpdate = oldMatrices;
            renderer.allowHiddenTransforms = oldTransforms;
            renderer.allowPivotParts = oldPivots;
            renderer.updateLight = oldLightSampling;
            renderer.ignoreVanillaVisibility = oldVisibility;
            renderer.interceptRendersIntoFigura = oldInterception;
            renderer.doIrisEmissiveFix = oldIris;
            renderer.offsetRenderLayers = oldOffsets;
        }
    }
}
