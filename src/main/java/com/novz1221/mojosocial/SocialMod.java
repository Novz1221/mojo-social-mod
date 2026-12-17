package com.novz1221.mojosocial;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;
import net.fabricmc.fabric.impl.client.screen.ScreenExtensions;

import com.novz1221.mojosocial.voice.AndroidVoiceEngine;
import com.novz1221.mojosocial.voice.VoiceEngine;

/** Entry point sisi klien. */
public final class SocialMod implements ClientModInitializer {

    public static final String MOD_ID = "mojosocial";

    public static Config CONFIG;
    public static SocialApi API;
    public static VoiceEngine VOICE;
    public static KeyMapping OPEN_KEY;

    @Override
    public void onInitializeClient() {
        CONFIG = Config.load();
        API = new SocialApi(CONFIG);

        // Voice boleh gagal (audio/socket tidak tersedia): pakai engine no-op.
        try {
            VOICE = new AndroidVoiceEngine(API, CONFIG);
        } catch (Throwable t) {
            System.err.println("[mojo-social] Voice tidak tersedia: " + t);
            VOICE = silentVoice();
        }

        KeyMapping.Category category =
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "general"));
        OPEN_KEY = new KeyMapping("key.mojosocial.open", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_G, category, 1);
        KeyMappingHelper.registerKeyMapping(OPEN_KEY);

        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "hud/voice"), new VoiceHud(CONFIG));

        // Tambahkan Social ke menu utama, di bawah tombol Realms.
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof TitleScreen)) return;

            int socialY = scaledHeight / 4 + 48 + 72;
            int centerX = scaledWidth / 2;
            boolean alreadyAdded = screen.children().stream()
                    .filter(child -> child instanceof AbstractWidget)
                    .map(child -> ((AbstractWidget) child).getMessage().getString())
                    .anyMatch("Social"::equals);
            if (alreadyAdded) return;

            // Geser Options/Quit ke bawah agar Social tidak menimpa tombol vanilla.
            for (var child : screen.children()) {
                if (child instanceof AbstractWidget widget
                        && widget.getX() >= centerX - 110
                        && widget.getX() <= centerX + 110
                        && widget.getY() >= socialY) {
                    widget.setY(widget.getY() + 24);
                }
            }

            Button socialButton = Button.builder(Component.translatable("menu.mojosocial.social"),
                            button -> client.gui.setScreen(new SocialScreen(API, CONFIG, VOICE)))
                    .bounds(centerX - 100, socialY, 200, 20)
                    .build();
            ScreenExtensions.getExtensions(screen).fabric_getButtons().add(socialButton);
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (OPEN_KEY.consumeClick()) {
                client.gui.setScreen(new SocialScreen(API, CONFIG, VOICE));
            }
            SocialScreen screen = SocialScreen.active();
            if (screen != null) {
                screen.tickPoll();
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            try {
                VOICE.leave();
            } catch (Throwable t) {
                System.err.println("[mojo-social] Gagal keluar voice: " + t);
            }
            try {
                CONFIG.save();
            } catch (Throwable t) {
                System.err.println("[mojo-social] Gagal menyimpan config: " + t);
            }
        });
    }

    /** Pengganti voice saat inisialisasi engine asli gagal. */
    private static VoiceEngine silentVoice() {
        return new VoiceEngine() {
            @Override
            public void join(String room, String username, VoiceEngine.Listener listener) {
                if (listener != null) listener.onError("Voice tidak tersedia di perangkat ini");
            }

            @Override
            public void setMuted(boolean muted) {
            }

            @Override
            public void leave() {
            }

            @Override
            public boolean isJoined() {
                return false;
            }
        };
    }
}
