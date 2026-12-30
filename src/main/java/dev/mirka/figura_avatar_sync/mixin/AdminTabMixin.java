package dev.mirka.figura_avatar_sync.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.datafixers.util.Pair;
import dev.mirka.figura_avatar_sync.AdminScreen;
import dev.mirka.figura_avatar_sync.RelayClient;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import net.minecraft.client.gui.screens.Screen;
import org.figuramc.figura.gui.widgets.PanelSelectorWidget;
import org.figuramc.figura.gui.widgets.PanelSelectorWidget.PanelIcon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = PanelSelectorWidget.class, remap = false)
abstract class AdminTabMixin {
    @Unique private List<Function<Screen, Pair<Screen, PanelIcon>>> sync$tabs;

    // Figura 0.1.6 has six built-ins (including two debug panels), then extension panels.
    // Use a per-selector copy for both sizing and iteration. Never mutate the global list.
    @ModifyExpressionValue(method = "<init>", at = @At(value = "FIELD",
            target = "Lorg/figuramc/figura/gui/widgets/PanelSelectorWidget;PANELS:Ljava/util/List;"))
    private List<Function<Screen, Pair<Screen, PanelIcon>>> sync$tabs(
            List<Function<Screen, Pair<Screen, PanelIcon>>> original) {
        if (sync$tabs == null) {
            sync$tabs = new ArrayList<>(original);
            if (RelayClient.isServerAdmin() && original.size() >= 6)
                sync$tabs.add(5, parent -> Pair.of(new AdminScreen(parent), PanelIcon.OTHER));
        }
        return sync$tabs;
    }
}
