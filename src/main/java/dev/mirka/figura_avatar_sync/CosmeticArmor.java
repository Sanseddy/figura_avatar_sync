package dev.mirka.figura_avatar_sync;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;


/** Sable renders layers directly, bypassing Cosmetic Armor Reworked's RenderPlayerEvent. */
public final class CosmeticArmor {
    private record Api(Method inventory, Method hidden, Method stack, Method layered, Field disabled) {}
    private static Api api = resolve();

    private static Api resolve() {
        boolean fork = ModList.get().isLoaded("cosmeticarmorreworkedforked");
        if (!fork && !ModList.get().isLoaded("cosmeticarmorreworked")) return null;
        try {
            var inventory = Class.forName("lain.mods.cos.api.CosArmorAPI").getMethod("getCAStacksClient", UUID.class);
            return new Api(inventory, inventory.getReturnType().getMethod("isSkinArmor", int.class),
                    inventory.getReturnType().getMethod("getStackInSlot", int.class),
                    fork ? Class.forName("lain.mods.cos.impl.ModConfigs").getMethod("getCosArmorStackRendering") : null,
                    Class.forName("lain.mods.cos.impl.client.PlayerRenderHandler").getField("Disabled"));
        } catch (ReflectiveOperationException | LinkageError e) {
            LogUtils.getLogger().warn("Cosmetic Armor API unavailable, retaining Sable equipment", e);
            return null;
        }
    }

    public static ItemStack visible(UUID owner, EquipmentSlot slot, ItemStack original) {
        if (api == null || owner == null || slot.getType() != EquipmentSlot.Type.HUMANOID_ARMOR) return original;
        try {
            if (api.disabled.getBoolean(null)) return original;
            // In stacked mode the fork injects its own second pass into HumanoidArmorLayer.
            if (api.layered != null && Boolean.TRUE.equals(api.layered.invoke(null))) return original;
            var items = api.inventory.invoke(null, owner);
            if (items == null) return original;
            int index = slot.getIndex();

            if (Boolean.TRUE.equals(api.hidden.invoke(items, index))) return ItemStack.EMPTY;
            var cosmetic = (ItemStack) api.stack.invoke(items, index);
            return cosmetic.isEmpty() ? original : cosmetic;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            api = null;
            LogUtils.getLogger().warn("Disabling Cosmetic Armor integration after API failure", e);
            return original;
        }
    }

    private CosmeticArmor() {}
}

