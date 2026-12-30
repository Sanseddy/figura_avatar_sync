package dev.mirka.figura_avatar_sync.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes ClientLevel's connection so the relay can recognise its server before the local player is created. */
@Mixin(ClientLevel.class)
public interface ClientLevelAccessor {
    @Accessor("connection")
    ClientPacketListener getConnection();
}
