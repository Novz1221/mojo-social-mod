package com.novz1221.mojosocial;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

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
