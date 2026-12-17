package com.novz1221.mojosocial;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

/** Konfigurasi lokal mod, disimpan di config/mojo-social.json relatif terhadap gameDir. */
public final class Config {
    private static final String PATH = "config/mojo-social.json";
    private static final String DEFAULT_DB_URL = "https://noba-be394-default-rtdb.asia-southeast1.firebasedatabase.app";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public String dbUrl = "https://noba-be394-default-rtdb.asia-southeast1.firebasedatabase.app";
    public String deviceId = "";
    public String username = "";
    public int micSensitivity = 90;
    public int volume = 90;
    public boolean voiceEnabled = true;
    public boolean hudEnabled = true;

    public Config() {
        // Gson memanggil konstruktor ini agar nilai bawaan tetap terpakai.
    }

    /** Baca konfigurasi; jika gagal atau tidak lengkap, pakai nilai bawaan. */
    public static Config load() {
        File file = new File(PATH);
        Config c;
        try {
            if (file.isFile()) {
                try (Reader r = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
                    Config loaded = GSON.fromJson(r, Config.class);
                    c = loaded != null ? loaded : new Config();
                }
            } else {
                c = new Config();
            }
        } catch (Throwable t) {
            System.err.println("[mojo-social] Gagal membaca " + PATH + ": " + t);
            c = new Config();
        }
        if (c.dbUrl == null || c.dbUrl.trim().isEmpty()) c.dbUrl = DEFAULT_DB_URL;
        if (c.username == null) c.username = "";
        if (c.deviceId == null || c.deviceId.isEmpty()) {
            c.deviceId = UUID.randomUUID().toString().replace("-", "");
            c.save();
        }
        return c;
    }

    /** Tulis konfigurasi; kegagalan hanya dilaporkan, tidak dilempar. */
    public void save() {
        try {
            File file = new File(PATH);
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                System.err.println("[mojo-social] Gagal membuat folder config");
                return;
            }
            try (Writer w = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                GSON.toJson(this, w);
            }
        } catch (Throwable t) {
            System.err.println("[mojo-social] Gagal menyimpan " + PATH + ": " + t);
        }
    }

    /** URL database tanpa spasi dan tanpa '/' di akhir. */
    public String getUrl() {
        String u = dbUrl == null ? "" : dbUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }
}
