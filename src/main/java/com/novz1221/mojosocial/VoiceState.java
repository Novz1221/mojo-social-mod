package com.novz1221.mojosocial;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** State voice yang dipakai bersama oleh panel dan HUD avatar strip. */
public final class VoiceState {
    private static final Set<String> PARTICIPANTS = new LinkedHashSet<>();
    private static final Set<String> SPEAKING = new LinkedHashSet<>();
    private static volatile String room = "";
    private static volatile boolean active = false;
    private static volatile boolean muted = false;

    private VoiceState() {
    }

    public static synchronized void join(String name) {
        room = name == null ? "" : name;
        active = true;
        PARTICIPANTS.clear();
        SPEAKING.clear();
        if (name != null && !name.isEmpty()) PARTICIPANTS.add(name);
    }

    public static synchronized void leave() {
        active = false;
        room = "";
        PARTICIPANTS.clear();
        SPEAKING.clear();
        muted = false;
    }

    public static synchronized void update(String self, java.util.Set<String> speakers, int remoteCount) {
        if (!active) return;
        PARTICIPANTS.clear();
        if (self != null && !self.isEmpty()) PARTICIPANTS.add(self);
        if (speakers != null) PARTICIPANTS.addAll(speakers);
        SPEAKING.clear();
        if (speakers != null) SPEAKING.addAll(speakers);
    }

    public static synchronized void setMuted(boolean value) {
        muted = value;
    }

    public static boolean active() {
        return active;
    }

    public static boolean muted() {
        return muted;
    }

    public static String room() {
        return room;
    }

    public static synchronized java.util.List<String> participants() {
        return Collections.unmodifiableList(new java.util.ArrayList<>(PARTICIPANTS));
    }

    public static synchronized boolean speaking(String name) {
        return SPEAKING.contains(name);
    }
}
