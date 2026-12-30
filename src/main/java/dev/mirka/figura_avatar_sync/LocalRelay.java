package dev.mirka.figura_avatar_sync;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@Mod(LocalRelay.MOD_ID)
public final class LocalRelay {
    public static final String MOD_ID = "figura_avatar_sync";

    public LocalRelay(IEventBus mod) {
        mod.addListener(this::payloads);
        NeoForge.EVENT_BUS.addListener(this::permissionNodes);
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent e) -> RelayServer.logout(e.getEntity()));
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> RelayServer.started(e.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> RelayServer.reset());
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> RelayServer.tick());
    }
    private void permissionNodes(PermissionGatherEvent.Nodes e) {
        e.addNodes(RelayServer.ADMIN_NODE);
    }
    private void payloads(RegisterPayloadHandlersEvent e) {
        e.registrar("1").optional().playBidirectional(Wire.TYPE, Wire.CODEC, (msg, ctx) -> {
            if (ctx.flow().isServerbound()) RelayServer.receive(msg, ctx);
            else RelayClient.receive(msg, ctx);
        });
    }
}
