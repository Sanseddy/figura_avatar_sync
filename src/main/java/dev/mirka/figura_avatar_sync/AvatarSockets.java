package dev.mirka.figura_avatar_sync;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.leo.sableplayerragdoll.block.entity.RagdollPartBlockEntity;
import dev.leo.sableplayerragdoll.block.entity.RagdollPartBlockEntity.BodyPart;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3d;

/** Close visual seams on the torso rig while keeping the rotation of each Sable rigid body. */
public final class AvatarSockets {
    private static final double ROOT_X = .5, ROOT_Y = .83, ROOT_Z = .5;
    private static final double TORSO_SCALE = .9375;
    private static final boolean TRACE = Boolean.getBoolean("figurasablecompat.traceSockets");
    private static final java.util.Set<String> TRACED = new java.util.HashSet<>();

    private AvatarSockets() {}
    public record Base(Matrix4f pose, Matrix3f normal) {
        public Base(PoseStack stack) { this(new Matrix4f(stack.last().pose()), new Matrix3f(stack.last().normal())); }
        PoseStack copy() {
            PoseStack out = new PoseStack();
            out.last().pose().set(pose);
            out.last().normal().set(normal);
            return out;
        }
    }

    /** Legacy Sable rendering is retained when a limb is severed or its original root isn't live. */
    public static PoseStack anchor(Base base, RagdollPartBlockEntity block, float size) {
        if (base == null || !(block.getLevel() instanceof ClientLevel level)) return trace(block, "no-base");
        var id = block.ragdollIdentity();
        if (id.severed() || id.owner() == null || id.limb() == null) return trace(block, "identity/severed=" + id.severed());
        ClientSubLevel child = Sable.HELPER.getContainingClient(block);
        if (child == null || child.isRemoved() || !id.limb().equals(child.getUniqueId())) return trace(block, "child");
        var container = SubLevelContainer.getContainer(level);
        if (container == null || !(container.getSubLevel(id.owner()) instanceof ClientSubLevel torso)
                || torso.isRemoved()) return trace(block, "torso-sublevel");

        BlockPos rootPos = torso.getPlot().getCenterBlock();
        if (!(level.getBlockEntity(rootPos) instanceof RagdollPartBlockEntity torsoBlock)
                || torsoBlock.bodyPart() != BodyPart.TORSO || torsoBlock.ragdollIdentity().severed()
                || !id.owner().equals(torsoBlock.ragdollIdentity().owner())
                || !id.owner().equals(torsoBlock.ragdollIdentity().limb())
                || !java.util.Objects.equals(block.skinProfile().getId(), torsoBlock.skinProfile().getId())) return trace(block, "torso-block");

        // Coordinates in a neutral vanilla model's pixel frame (+Y down).
        // The parent and child anchors represent the same anatomical seam.
        Socket socket = socket(block.bodyPart());
        Vector3d rootTarget = new Vector3d(
                rootPos.getX() + ROOT_X + socket.parentX * TORSO_SCALE * size / 16.0,
                rootPos.getY() + ROOT_Y - socket.parentY * TORSO_SCALE * size / 16.0,
                rootPos.getZ() + ROOT_Z);
        // Match Sable's block-entity renderer, not the differently timed BER delta.
        torso.renderPose().transformPosition(rootTarget);
        rootTarget.y += supportShift(torso.renderPose(), size);
        child.renderPose().transformPositionInverse(rootTarget);
        BlockPos pos = block.getBlockPos();
        double x = rootTarget.x - pos.getX(), y = rootTarget.y - pos.getY(), z = rootTarget.z - pos.getZ();
        double shift = distanceFromVanillaJointSquared(block.bodyPart(), x, y, z);
        if (!Double.isFinite(shift)) return null;

        PoseStack out = base.copy();
        out.translate(x, y, z);
        out.mulPose(Axis.YP.rotationDegrees(180f));
        float scale = block.bodyPart().renderScale() * size;
        out.scale(-scale, -scale, scale);
        out.translate(-socket.childX / 16.0, -socket.childY / 16.0, 0.0);
        if (TRACE && TRACED.add(block.ragdollIdentity().owner() + ":" + block.bodyPart() + ":closed")) {
            com.mojang.logging.LogUtils.getLogger().info(
                    "[Figura Sable] Closed {} socket (native reference displacement: {} blocks)",
                    block.bodyPart(), Math.sqrt(distanceFromVanillaJointSquared(block.bodyPart(), x, y, z)));
        }
        return out;
    }

    public static double supportShift(dev.ryanhcode.sable.companion.math.Pose3dc pose, float size) {
        if (size == 1f) return 0;
        var origin = new Vector3d();
        var axis = new Vector3d();
        pose.transformPosition(origin);
        pose.transformPosition(axis.set(0, 1, 0));
        double up = axis.y - origin.y;
        pose.transformPosition(axis.set(1, 0, 0));
        double right = axis.y - origin.y;
        pose.transformPosition(axis.set(0, 0, 1));
        return RigSupport.shift(size, up, right, axis.y - origin.y);
    }

    private static PoseStack trace(RagdollPartBlockEntity block, String reason) {
        if (TRACE && TRACED.add(block.ragdollIdentity().owner() + ":" + block.bodyPart() + ":" + reason))
            com.mojang.logging.LogUtils.getLogger().info("[Figura Sable] Unanchored {}: {}", block.bodyPart(), reason);
        return null;
    }

    private static double distanceFromVanillaJointSquared(BodyPart part, double x, double y, double z) {
        // Sable Ragdolls 0.8.1's expected child-side joint locations; used only
        // for diagnostics. Severed limbs are identified by their actual ownership metadata.
        double side = part == BodyPart.LEFT_LEG ? .06 : -.06;
        double expectedX = switch(part) {
            case HEAD, TORSO -> .5;
            case LEFT_ARM, RIGHT_ARM -> .44;
            case LEFT_LEG, RIGHT_LEG -> .44 - side;
        };
        double expectedY = switch(part) {
            case HEAD -> .23;
            case TORSO -> ROOT_Y;
            default -> .8;
        };
        double dx = x - expectedX, dy = y - expectedY, dz = z - .5;
        return dx * dx + dy * dy + dz * dz;
    }

    private static Socket socket(BodyPart part) {
        return switch (part) {
            case HEAD, TORSO -> new Socket(0, 0, 0, 0);
            case LEFT_ARM -> new Socket(3.88, 1.5, 4, 1.5);
            case RIGHT_ARM -> new Socket(-3.88, 1.5, -4, 1.5);
            case LEFT_LEG -> new Socket(1.9, 11.9, 1.9, 12);
            case RIGHT_LEG -> new Socket(-1.9, 11.9, -1.9, 12);
        };
    }

    private record Socket(double parentX, double parentY, double childX, double childY) {}
}