package dev.mirka.figura_avatar_sync;

import java.nio.file.Path;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.figuramc.figura.gui.widgets.Button;

/** A blocked selection is never loaded before explicit local-only consent. */
public final class BlockScreen extends Screen {
    private final Screen parent;
    private final Path path;
    private final net.minecraft.network.Connection session;
    private int panelWidth, top, panelHeight;
    private java.util.List<net.minecraft.util.FormattedCharSequence> lines;

    BlockScreen(Screen parent, Path path, net.minecraft.network.Connection session) {
        super(Component.translatable(Messages.BLOCK_TITLE));
        this.parent = parent;
        this.path = path;
        this.session = session;
    }

    @Override protected void init() {
        panelWidth = Math.min(width - 24, 324);
        lines = font.split(Component.translatable(Messages.BLOCK_BODY), panelWidth - 32);
        panelHeight = 78 + lines.size() * 12;
        top = (height - panelHeight) / 2;
        addRenderableOnly(this::drawNotice);
        int w = (panelWidth - 30) / 2;
        int y = top + panelHeight - 33;
        addRenderableWidget(new Button(width / 2 - w - 3, y, w, 20,
                Component.translatable(Messages.BLOCK_CONTINUE), null, b -> {
                    onClose();
                    RelayClient.acceptLocal(path, session);
                }));
        addRenderableWidget(new Button(width / 2 + 3, y, w, 20, Component.translatable("gui.cancel"),
                null, b -> onClose()));
    }

    @Override public void onClose() { minecraft.setScreen(parent); }

    private void drawNotice(GuiGraphics g, int x, int y, float tick) {
        int left = (width - panelWidth) / 2;
        g.fill(left, top, left + panelWidth, top + panelHeight, 0xF3081116);
        g.renderOutline(left, top, panelWidth, panelHeight, 0xFF9A434D);
        g.drawCenteredString(font, title, width / 2, top + 13, 0xFF5555);
        for (int i = 0; i < lines.size(); i++)
            g.drawCenteredString(font, lines.get(i), width / 2, top + 32 + 12 * i, 0xFF7777);
    }
}
