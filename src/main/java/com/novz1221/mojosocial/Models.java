package com.novz1221.mojosocial;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bentuk data yang dipakai bersama antar modul social. */
public final class Models {
    /** Baris users/{key}. n = nama, a = salt, s = hash password, d = deviceId. */
    public static final class User {
        public String n, s, a, d;
    }

    public static final class ChatMessage {
        public String u, t;
        public long ts;

        public ChatMessage() {
        }

        public ChatMessage(String u, String t) {
            this.u = u;
            this.t = t;
            this.ts = System.currentTimeMillis();
        }
    }

    public static final class Peer {
        public String u, host;
        public int port;
        public long ts;

        public Peer() {
        }
    }

    /** Kunci objek sebagai List<String>, diurutkan agar deterministik. */
    public static List<String> keys(JsonObject o) {
        List<String> out = new ArrayList<>();
        if (o != null) out.addAll(o.keySet());
        Collections.sort(out);
        return out;
    }

    /** Ambil nilai sebagai String, kembalikan fallback bila kosong atau bukan primitif. */
    public static String asString(JsonElement e, String fallback) {
        if (e == null || e.isJsonNull()) return fallback;
        try {
            return e.getAsString();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }
}
