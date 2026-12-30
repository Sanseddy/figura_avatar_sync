package dev.mirka.figura_avatar_sync;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import net.neoforged.fml.loading.FMLLoader;

/** Keep optional integrations (Sable Ragdolls, FiguraSVC) from touching absent target classes. */
public final class OptionalSableMixins implements IMixinConfigPlugin {
    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String target, String mixin) {
        String name = mixin.substring(mixin.lastIndexOf('.') + 1);
        var mods = FMLLoader.getLoadingModList();
        if ("FiguraSVCSoundCompatMixin".equals(name)) {
            return mods != null && mods.getModFileById("figurasvc") != null
                    && mods.getModFileById("voicechat") != null
                    && mods.getModFileById("figurasvc").getMods().stream().anyMatch(mod ->
                        mod.getModId().equals("figurasvc") && mod.getVersion().toString().split("[+]", 2)[0].equals("2.0.1"));
        }
        if (!Set.of("RagdollCameraMixin", "RagdollPartRendererMixin", "AvatarPartFilterMixin", "AvatarRenderStateAccessor").contains(name)) {
            return true;
        }
        return mods != null && mods.getModFileById("sable_player_ragdoll") != null;
    }
    @Override public void acceptTargets(Set<String> own, Set<String> other) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode c, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode c, String mixin, IMixinInfo info) {}
}
