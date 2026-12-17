package com.novz1221.mojosocial;

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.List;

/** Avatar strip di pojok kiri atas saat voice aktif; cincin hijau menandakan sedang bicara. */
public final class VoiceHud implements HudElement {
    private static final int X = 6;
    private static final int Y = 6;
    private static final int SIZE = 20;
    private static final int GAP = 4;
    private static final int MAX = 6;
    private static final int PANEL = 0xFF1F2128;
    private static final int GREEN = 0xFF66BB6A;
    private static final int TEXT = 0xFFE6E6E6;
    private static final int ACCENT = 0xFFA8C7FA;
    private static final int MUTED = 0xFFE57373;

    private final Config config;

    public VoiceHud(Config config) {
        this.config = config;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
        if (config == null || !config.hudEnabled || !VoiceState.active()) return;
        // SocialScreen menggambar strip peserta sendiri; cegah HUD dobel
        // dan cincin hijau ganda saat panel voice sedang terbuka.
        if (SocialScreen.active() != null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        List<String> names = VoiceState.participants();
        int shown = Math.min(MAX, names.size());
        if (shown == 0) return;

        int width = shown * (SIZE + GAP) - GAP;
        g.fill(X - 3, Y - 3, X + width + 3, Y + SIZE + 3, PANEL);

        Font font = mc.font;
        int x = X;
        for (int i = 0; i < shown; i++) {
            String name = names.get(i);
            if (VoiceState.speaking(name)) {
                g.fill(x - 2, Y - 2, x + SIZE + 2, Y + SIZE + 2, GREEN);
            }
            g.fill(x, Y, x + SIZE, Y + SIZE, 0xFF3A3F4B);
            String initial = name.isEmpty() ? "?" : String.valueOf(Character.toUpperCase(name.charAt(0)));
            g.text(font, initial, x + 6, Y + 5, TEXT, false);
            x += SIZE + GAP;
        }

        String label = VoiceState.room();
        if (VoiceState.muted()) label += " [mute]";
        g.text(font, label, X, Y + SIZE + 6, VoiceState.muted() ? MUTED : ACCENT, false);
    }
}
