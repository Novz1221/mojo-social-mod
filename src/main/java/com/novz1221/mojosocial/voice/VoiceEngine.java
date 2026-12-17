package com.novz1221.mojosocial.voice;

import java.util.Set;

/**
 * Abstraksi mesin voice untuk Minecraft Java 26.3 di Android (Mojo/Pojav).
 * Implementasi konkret: {@link AndroidVoiceEngine}.
 */
public interface VoiceEngine {

    /**
     * Callback kejadian voice. Dipanggil langsung dari thread internal engine;
     * pemanggil UI wajib me-marshal ke thread game sebelum menyentuh dunia.
     */
    public interface Listener {
        void onJoined();

        void onError(String message);

        void onSpeaking(Set<String> speakers);

        void onRemoteCount(int count);

        /** Semua peserta aktif, termasuk yang sedang diam. */
        default void onParticipants(Set<String> participants) {
        }
    }

    /** Gabung ke room voice. Melempar Exception bila audio/socket tidak tersedia. */
    void join(String room, String username, Listener listener) throws Exception;

    /** Aktif/nonaktifkan mikrofon (saat mute tetap kirim frame Opus senyap). */
    void setMuted(boolean muted);

    /** Keluar dari room dan menutup semua resource. Aman dipanggil berulang kali. */
    void leave();

    /** Status apakah saat ini sedang tergabung. */
    boolean isJoined();
}
