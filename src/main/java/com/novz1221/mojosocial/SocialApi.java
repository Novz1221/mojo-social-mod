package com.novz1221.mojosocial;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Klien REST untuk Firebase Realtime Database, tanpa Firebase SDK. */
public final class SocialApi {
    public interface Callback {
        /** error null jika sukses; json bisa JsonObject/JsonArray/JsonPrimitive/JsonNull atau null. */
        void done(Object json, String error);
    }

    public static final int MIN_PASSWORD = 6, MAX_PASSWORD = 64;
    public static final int MAX_ACCOUNTS_PER_DEVICE = 2;

    private static final Gson GSON = new Gson();
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final Config config;

    public SocialApi(Config config) {
        this.config = config != null ? config : new Config();
    }

    public Config config() {
        return config;
    }

    public static String key(String name) {
        if (name == null) return "";
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
    }

    public static boolean validName(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{3,16}");
    }

    public static String validatePassword(String pw) {
        if (pw == null || pw.length() < MIN_PASSWORD) return "Password minimal " + MIN_PASSWORD + " karakter";
        if (pw.length() > MAX_PASSWORD) return "Password maksimal " + MAX_PASSWORD + " karakter";
        return null;
    }

    /** Salt acak 16 byte, ditulis sebagai 32 karakter hex. */
    public static String newSalt() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return hex(b);
    }

    /** PBKDF2WithHmacSHA1, 20000 iterasi, 256 bit, hasil hex. */
    public static String hashPassword(String password, String saltHex) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), unhex(saltHex), 20000, 256);
        try {
            byte[] d = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
            return hex(d);
        } finally {
            spec.clearPassword();
        }
    }

    /** Perbandingan konstan-waktu untuk dua string dengan panjang sama. */
    public static boolean constantEquals(String a, String b) {
        if (a == null || b == null) return false;
        if (a.length() != b.length()) return false;
        int r = 0;
        for (int i = 0; i < a.length(); i++) r |= a.charAt(i) ^ b.charAt(i);
        return r == 0;
    }

    // ---- REST helpers. Request synchronous, callback dipanggil di thread pemanggil. ----

    public void get(String path, Callback cb) {
        request("GET", path, null, cb);
    }

    public void put(String path, Object body, Callback cb) {
        request("PUT", path, body, cb);
    }

    public void delete(String path, Callback cb) {
        request("DELETE", path, null, cb);
    }

    /** PATCH lewat POST + x-http-method-override. */
    public void patch(String path, Object body, Callback cb) {
        String p = path == null ? "" : path;
        request("POST", p + (p.contains("?") ? "&" : "?") + "x-http-method-override=PATCH", body, cb);
    }

    private void request(String method, String path, Object body, Callback cb) {
        Object result = null;
        String error = null;
        try {
            String base = config.getUrl();
            if (base.isEmpty()) throw new IllegalStateException("URL database belum diatur");
            String p = path == null ? "" : path;
            String full;
            int q = p.indexOf('?');
            if (q >= 0) full = base + "/" + p.substring(0, q) + ".json" + p.substring(q);
            else full = base + "/" + p + ".json";

            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(full))
                    .timeout(Duration.ofSeconds(8));
            if (body != null) {
                // String dibungkus Gson agar menjadi JSON string, bukan JSON mentah.
                String payload = body instanceof String ? GSON.toJson((String) body) : GSON.toJson(body);
                b.header("Content-Type", "application/json");
                b.method(method, HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }

            HttpResponse<String> res = CLIENT.send(b.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int code = res.statusCode();
            if (code >= 400) {
                error = code == 401 || code == 403
                        ? "Ditolak oleh aturan database (rules)"
                        : "HTTP " + code;
            } else {
                result = parse(res.body());
            }
        } catch (Throwable t) {
            error = t.getMessage() == null ? t.toString() : t.getMessage();
        }
        deliver(cb, result, error);
    }

    private static Object parse(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty() || t.equals("null")) return null;
        try {
            return JsonParser.parseString(t);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Callback yang gagal tidak boleh membuat mod crash. */
    private static void deliver(Callback cb, Object json, String error) {
        if (cb == null) return;
        try {
            cb.done(json, error);
        } catch (Throwable ignored) {
        }
    }

    // ---- Akun dengan password ----

    /** Daftar akun baru. Berhasil berarti langsung masuk. */
    public void register(String name, String password, Callback cb) {
        if (!validName(name)) {
            deliver(cb, null, "Username 3-16 karakter: huruf, angka, garis bawah");
            return;
        }
        String pwErr = validatePassword(password);
        if (pwErr != null) {
            deliver(cb, null, pwErr);
            return;
        }
        final String path = "users/" + key(name);
        get(path, (json, err) -> {
            if (err != null) {
                deliver(cb, null, err);
                return;
            }
            if (json instanceof JsonObject) {
                deliver(cb, null, "Username sudah dipakai. Pilih yang lain, atau tekan Masuk kalau itu akunmu.");
                return;
            }
            final String dev = deviceId();
            final String devPath = "devices/" + dev;
            get(devPath, (dj, derr) -> {
                // Bila rules menolak pembacaan devices, pendaftaran tetap jalan tanpa batas.
                if (derr == null && dj instanceof JsonObject
                        && ((JsonObject) dj).size() >= MAX_ACCOUNTS_PER_DEVICE) {
                    deliver(cb, null, "Batas " + MAX_ACCOUNTS_PER_DEVICE
                            + " akun per HP sudah tercapai. Masuk ke salah satu akunmu.");
                    return;
                }
                final String salt = newSalt();
                String hash;
                try {
                    hash = hashPassword(password, salt);
                } catch (Exception e) {
                    deliver(cb, null, "Gagal memproses password: " + message(e));
                    return;
                }
                JsonObject o = new JsonObject();
                o.addProperty("n", name);
                o.addProperty("a", salt);
                o.addProperty("s", hash);
                o.addProperty("d", dev);
                put(path, o, (j, e) -> {
                    if (e != null) {
                        deliver(cb, null, e);
                        return;
                    }
                    // Catatan akun di HP ini; gagal pun tidak menggagalkan pendaftaran.
                    put(devPath + "/" + key(name), Boolean.TRUE, (j2, e2) -> { });
                    config.username = name;
                    config.save();
                    deliver(cb, Boolean.TRUE, null);
                });
            });
        });
    }

    /** Masuk ke akun yang sudah terdaftar. */
    public void login(String name, String password, Callback cb) {
        if (!validName(name)) {
            deliver(cb, null, "Username 3-16 karakter: huruf, angka, garis bawah");
            return;
        }
        if (password == null || password.isEmpty()) {
            deliver(cb, null, "Isi password");
            return;
        }
        final String path = "users/" + key(name);
        get(path, (json, err) -> {
            if (err != null) {
                deliver(cb, null, err);
                return;
            }
            if (!(json instanceof JsonObject)) {
                deliver(cb, null, "Akun belum terdaftar. Tekan Daftar.");
                return;
            }
            JsonObject u = (JsonObject) json;
            String stored = str(u, "s", "");
            String salt = str(u, "a", "");
            String shown = str(u, "n", name);
            if (salt.isEmpty()) {
                // Akun lama tanpa salt tidak bisa diverifikasi di sini.
                deliver(cb, null, "Username sudah dipakai orang lain");
                return;
            }
            try {
                if (!constantEquals(hashPassword(password, salt), stored)) {
                    deliver(cb, null, "Password salah");
                    return;
                }
            } catch (Exception e) {
                deliver(cb, null, "Gagal memeriksa password: " + message(e));
                return;
            }
            config.username = shown;
            config.save();
            deliver(cb, Boolean.TRUE, null);
        });
    }

    private String deviceId() {
        if (config.deviceId == null || config.deviceId.isEmpty()) {
            config.deviceId = UUID.randomUUID().toString().replace("-", "");
            config.save();
        }
        return config.deviceId;
    }

    private static String str(JsonObject o, String field, String fallback) {
        JsonElement e = o == null ? null : o.get(field);
        return Models.asString(e, fallback);
    }

    private static String message(Throwable t) {
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    private static String hex(byte[] b) {
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xff;
            out[2 * i] = HEX[v >>> 4];
            out[2 * i + 1] = HEX[v & 0x0f];
        }
        return new String(out);
    }

    private static byte[] unhex(String h) {
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }
}
