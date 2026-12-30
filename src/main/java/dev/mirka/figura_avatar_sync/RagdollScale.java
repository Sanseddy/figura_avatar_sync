package dev.mirka.figura_avatar_sync;

import dev.leo.sableplayerragdoll.block.entity.RagdollPartBlockEntity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

public final class RagdollScale {
    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND};

    public static float resolve(RagdollPartBlockEntity block) {
        var level = block.getLevel();
        if (level == null) return 1f;
        var id = block.skinProfile().getId();
        if (!block.isCorpse() && id != null) {
            var player = level.getPlayerByUUID(id);
            if (player != null) return player.getScale();
        }
        // The respawned player can have entirely different equipment. Read the doll's real slots.
        var scale = new AttributeInstance(Attributes.SCALE, ignored -> {});
        for (var slot : SLOTS) {
            var stack = block.itemBySlot(slot);
            if (!stack.isEmpty()) stack.forEachModifier(slot, (attribute, modifier) -> {
                if (attribute.equals(Attributes.SCALE)) scale.addOrUpdateTransientModifier(modifier);
            });
        }
        double value = scale.getValue();
        return Double.isFinite(value) ? (float) value : 1f;
    }

    private RagdollScale() {}
}
