package dev.mirka.figura_avatar_sync;

import com.mojang.authlib.GameProfile;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.resources.PlayerSkin;
import org.figuramc.figura.avatar.Avatar;
import org.figuramc.figura.avatar.AvatarManager;

/** A neutral GUI entity, never added to the world or the global avatar cache. */
public final class PreviewPlayer extends RemotePlayer {
    private final Avatar avatar;
    private final PlayerSkin skin;

    PreviewPlayer(ClientLevel level, UUID id, Avatar avatar, PlayerSkin skin) {
        super(level, new GameProfile(id, "Preview"));
        this.avatar = avatar;
        this.skin = skin;
    }

    public Avatar avatar() { return AvatarManager.panic ? null : avatar; }

    @Override public PlayerSkin getSkin() { return skin != null ? skin : super.getSkin(); }
}
