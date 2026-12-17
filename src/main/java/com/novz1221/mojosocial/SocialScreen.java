package com.novz1221.mojosocial;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import com.novz1221.mojosocial.voice.VoiceEngine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * UI social (teman, voice, chat, akun, request) untuk Minecraft 26.3.
 * Semua hasil jaringan di-marshal ke thread game sebelum menyentuh widget.
 */
public class SocialScreen extends Screen {

    // Palet: panel gelap, aksen biru, teks terang.
    private static final int PANEL = 0xFF1F2128;
    private static final int ACCENT = 0xFFA8C7FA;
    private static final int TEXT = 0xFFE6E6E6;
    private static final int GREEN = 0xFF66BB6A;
    private static final int BUTTON = 0xFF2A2E39;
    private static final int BUTTON_HOVER = 0xFF3A3F4B;

    private static final int PAD = 8;
    private static final int TAB_Y = 8;
    private static final int TAB_H = 24;
    private static final int CONTENT_TOP = TAB_Y + TAB_H + 4;
    private static final long POLL_MS = 3000L;
    private static final int MAX_CHAT = 12;
    private static final String[] TABS = { "Teman", "Voice", "Chat", "Akun", "Request" };

    private final SocialApi api;
    private final Config config;
    private final VoiceEngine voice;

    private int tab;
    private final List<Hitbox> tabBoxes = new ArrayList<>();
    private final List<Hitbox> buttons = new ArrayList<>();

    private EditBox chatBox;
    private EditBox usernameBox;
    private EditBox passwordBox;
    private EditBox dbUrlBox;
    private EditBox roomBox;
    private EditBox friendBox;

    private final List<Models.ChatMessage> messages = new ArrayList<>();
    private final List<String> friends = new ArrayList<>();
    private final List<String> requests = new ArrayList<>();
    private final List<String> rooms = new ArrayList<>();
    private String selectedChatFriend = "";

    private final Set<String> speaking = new HashSet<>();
    private final Set<String> participants = new LinkedHashSet<>();
    private int remoteCount;
    private boolean muted;
    private String status = "";
    private long lastPoll;
    private static SocialScreen active;

    /** Hitbox tombol sederhana: kotak + label + aksi klik. */
    private record Hitbox(int x, int y, int w, int h, String label, Runnable click) {
        boolean contains(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    public SocialScreen(SocialApi api, Config config, VoiceEngine voice) {
        super(Component.literal("Mojo Social"));
        this.api = api;
        this.config = config != null ? config : new Config();
        this.voice = voice;
    }

    @Override
    protected void init() {
        super.init();
        rebuild();
        active = this;
        // 26.3 memakai SDL text input: aktifkan saat layar dibuka.
        minecraft.onTextInputFocusChange(this, true);
    }

    @Override
    public void removed() {
        // Matikan text input SDL sebelum super.removed().
        minecraft.onTextInputFocusChange(this, false);
        if (active == this) active = null;
        super.removed();
    }

    /** Layar social yang sedang terbuka, dipakai SocialMod untuk polling. */
    public static SocialScreen active() {
        return active;
    }

    @Override
    protected void repositionElements() {
        super.repositionElements();
        rebuild();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean isInputCaptured() {
        return focused(chatBox) || focused(usernameBox) || focused(passwordBox)
                || focused(dbUrlBox) || focused(roomBox);
    }

    private boolean focused(EditBox box) {
        return box != null && box.isFocused();
    }

    /** Tambahkan hitbox lama dan widget asli agar mouse serta touch sama-sama bekerja. */
    private void addButton(int x, int y, int w, int h, String label, Runnable action) {
        buttons.add(new Hitbox(x, y, w, h, label, action));
        addRenderableWidget(Button.builder(Component.literal(label), button -> action.run())
                .bounds(x, y, w, h)
                .build());
    }

    /** Bangun ulang widget + hitbox; widget lama dibersihkan agar tidak menumpuk. */
    private void rebuild() {
        clearWidgets();
        chatBox = null;
        usernameBox = null;
        passwordBox = null;
        dbUrlBox = null;
        roomBox = null;
        friendBox = null;
        tabBoxes.clear();
        buttons.clear();

        int tw = width / 5;
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            tabBoxes.add(new Hitbox(i * tw, TAB_Y, tw - 2, TAB_H, TABS[i], () -> switchTab(idx)));
            // Gunakan widget asli agar klik mouse/touch Android diproses Screen.
            addRenderableWidget(Button.builder(Component.literal(TABS[i]), button -> switchTab(idx))
                    .bounds(i * tw, TAB_Y, tw - 2, TAB_H)
                    .build());
        }
        switch (tab) {
            case 0 -> buildFriends();
            case 1 -> buildVoice();
            case 2 -> buildChat();
            case 3 -> buildAccount();
            case 4 -> buildRequests();
            default -> buildFriends();
        }
    }

    private void switchTab(int next) {
        if (next < 0 || next >= TABS.length || next == tab) return;
        tab = next;
        rebuild();
        refresh();
    }

    private EditBox makeBox(int x, int y, int w, int h, String value) {
        EditBox box = new EditBox(font, x, y, w, h, Component.literal(""));
        box.setBordered(true);
        box.setTextShadow(false);
        box.setTextColor(TEXT);
        box.setValue(value == null ? "" : value);
        addRenderableWidget(box);
        return box;
    }

    // ---- Layout per tab ----

    private int listTop() {
        return CONTENT_TOP + 30;
    }

    private int rowY(int i) {
        return listTop() + i * 22;
    }

    private boolean rowVisible(int i) {
        return rowY(i) + 20 < height - 12;
    }

    private String me() {
        String n = config.username;
        return n == null ? "" : n;
    }

    private static String chatRoom(String a, String b) {
        String left = SocialApi.key(a);
        String right = SocialApi.key(b);
        return left.compareTo(right) <= 0 ? left + "__" + right : right + "__" + left;
    }

    private String messagePath() {
        return "messages/" + (selectedChatFriend.isEmpty()
                ? "umum" : chatRoom(me(), selectedChatFriend));
    }

    private void openPrivateChat(String friend) {
        selectedChatFriend = friend == null ? "" : friend;
        tab = 2;
        rebuild();
        refresh();
    }

    private void callFriend(String friend) {
        String room = "call_" + chatRoom(me(), friend);
        async(() -> api.put("rooms/" + SocialApi.key(room), Boolean.TRUE, (json, err) ->
                game(() -> {
                    if (err != null) {
                        status = err;
                    } else {
                        status = "Memanggil " + friend + "...";
                        joinRoom(room);
                    }
                })));
    }

    private void buildFriends() {
        String self = me();
        friendBox = makeBox(PAD + 4, height - 34, 180, 20, "");
        addButton(PAD + 192, height - 34, 80, 20, "Tambah", () -> {
            String friend = friendBox.getValue() == null ? "" : friendBox.getValue().trim();
            if (!SocialApi.validName(friend)) {
                status = "Username teman tidak valid.";
                return;
            }
            if (SocialApi.key(friend).equals(SocialApi.key(self))) {
                status = "Tidak bisa menambahkan diri sendiri.";
                return;
            }
            async(() -> api.put("requests/" + SocialApi.key(friend) + "/" + SocialApi.key(self),
                    self, (json, err) -> game(() -> {
                        status = err == null ? "Request terkirim: " + friend : err;
                        if (err == null) friendBox.setValue("");
                    })));
        });
        for (int i = 0; i < friends.size() && rowVisible(i); i++) {
            String friend = friends.get(i);
            int y = rowY(i);
            addButton(width - 220, y, 64, 18, "Chat", () -> openPrivateChat(friend));
            addButton(width - 150, y, 64, 18, "Panggil", () -> callFriend(friend));
            addButton(width - 80, y, 64, 18, "Hapus", () ->
                    async(() -> api.delete("friends/" + SocialApi.key(self) + "/" + SocialApi.key(friend),
                            (json, err) -> game(() -> {
                                status = err == null ? "Dihapus: " + friend : err;
                                refresh();
                            }))));
        }
    }

    private void buildRequests() {
        String self = me();
        for (int i = 0; i < requests.size() && rowVisible(i); i++) {
            String other = requests.get(i);
            int y = rowY(i);
            addButton(width - 90, y, 64, 18, "Terima", () ->
                    async(() -> {
                        api.put("friends/" + SocialApi.key(self) + "/" + SocialApi.key(other),
                                Boolean.TRUE, null);
                        api.put("friends/" + SocialApi.key(other) + "/" + SocialApi.key(self),
                                Boolean.TRUE, null);
                        api.delete("requests/" + SocialApi.key(other) + "/" + SocialApi.key(self),
                                (json, err) -> game(() -> {
                                    status = err == null ? "Teman ditambahkan: " + other : err;
                                    refresh();
                                }));
                    }));
        }
    }

    private void buildVoice() {
        for (int i = 0; i < rooms.size() && rowVisible(i); i++) {
            String room = rooms.get(i);
            int y = rowY(i);
            addButton(width - 90, y, 64, 18, "Join", () -> joinRoom(room));
        }

        roomBox = makeBox(PAD + 4, height - 64, 200, 20, "");
        addButton(PAD + 212, height - 64, 92, 20, "Buat Room", () -> {
            String name = roomBox.getValue() == null ? "" : roomBox.getValue().trim();
            if (name.isEmpty()) {
                status = "Nama room kosong.";
                return;
            }
            async(() -> api.put("rooms/" + SocialApi.key(name), Boolean.TRUE, (json, err) ->
                    game(() -> {
                        if (err != null) status = err;
                        else {
                            status = "Room dibuat: " + name;
                            joinRoom(name);
                        }
                    })));
        });
        addButton(width - 250, CONTENT_TOP + 6, 84, 18,
                config.hudEnabled ? "HUD: Nyala" : "HUD: Mati", () -> {
            config.hudEnabled = !config.hudEnabled;
            config.save();
            status = config.hudEnabled ? "HUD avatar dinyalakan." : "HUD avatar dimatikan.";
            rebuild();
        });
        addButton(width - 160, height - 64, 70, 20, "Keluar", () -> {
            try {
                voice.leave();
                VoiceState.leave();
                participants.clear();
                speaking.clear();
                remoteCount = 0;
                status = "Keluar dari voice.";
            } catch (Throwable t) {
                status = String.valueOf(t.getMessage());
            }
        });
        addButton(width - 84, height - 64, 70, 20, muted ? "Unmute" : "Mute", () -> {
            try {
                muted = !muted;
                voice.setMuted(muted);
                VoiceState.setMuted(muted);
                status = muted ? "Mikrofon dimatikan." : "Mikrofon dinyalakan.";
            } catch (Throwable t) {
                status = String.valueOf(t.getMessage());
            }
        });
    }

    private void buildChat() {
        chatBox = makeBox(PAD + 4, height - 34, width - 2 * PAD - 8, 20, "");
        chatBox.setFocused(true);
        addButton(width - 92, CONTENT_TOP + 6, 80, 18, "Publik",
                () -> openPrivateChat(""));
    }

    private void buildAccount() {
        usernameBox = makeBox(PAD + 90, CONTENT_TOP + 30, 230, 20, me());
        passwordBox = makeBox(PAD + 90, CONTENT_TOP + 58, 230, 20, "");
        dbUrlBox = makeBox(PAD + 90, CONTENT_TOP + 86, 300, 20, config.dbUrl);

        addButton(PAD + 8, CONTENT_TOP + 116, 80, 20, "Daftar", () -> auth(true));
        addButton(PAD + 96, CONTENT_TOP + 116, 80, 20, "Masuk", () -> auth(false));
        addButton(PAD + 184, CONTENT_TOP + 116, 80, 20, "Simpan", () -> {
            config.dbUrl = dbUrlBox.getValue() == null ? "" : dbUrlBox.getValue().trim();
            config.save();
            status = "URL database disimpan.";
        });
    }

    private void auth(boolean register) {
        String user = usernameBox.getValue() == null ? "" : usernameBox.getValue().trim();
        String pass = passwordBox.getValue() == null ? "" : passwordBox.getValue();
        if (!SocialApi.validName(user)) {
            status = "Username 3-16 karakter: huruf, angka, garis bawah";
            return;
        }
        String pwErr = SocialApi.validatePassword(pass);
        if (pwErr != null) {
            status = pwErr;
            return;
        }
        SocialApi.Callback cb = (json, err) -> game(() -> {
            status = err != null ? err : (register ? "Daftar berhasil." : "Masuk berhasil.");
            if (err == null) {
                config.username = user;
                config.save();
                refresh();
            }
        });
        async(() -> {
            if (register) api.register(user, pass, cb);
            else api.login(user, pass, cb);
        });
    }

    // ---- Jaringan ----

    /** Jalankan request di thread sendiri: SocialApi bersifat sinkron. */
    private void async(Runnable work) {
        Thread t = new Thread(work, "mojo-social-api");
        t.setDaemon(true);
        t.start();
    }

    /** Marshal semua callback ke thread game. */
    private void game(Runnable work) {
        Minecraft.getInstance().execute(work);
    }

    /** Ambil ulang data sesuai tab aktif. */
    private void refresh() {
        String self = me();
        switch (tab) {
            case 0 -> {
                if (self.isEmpty()) return;
                async(() -> api.get("friends/" + SocialApi.key(self), (json, err) -> game(() -> {
                    friends.clear();
                    if (json instanceof JsonObject o) friends.addAll(Models.keys(o));
                })));
            }
            case 1 -> async(() -> api.get("rooms", (json, err) -> game(() -> {
                rooms.clear();
                if (json instanceof JsonObject o) rooms.addAll(Models.keys(o));
            })));
            case 2 -> {
                if (self.isEmpty()) return;
                async(() -> api.get(messagePath(), (json, err) -> game(() -> {
                    messages.clear();
                    if (json instanceof JsonObject o) {
                        for (String k : Models.keys(o)) {
                            JsonElement e = o.get(k);
                            if (e == null || !e.isJsonObject()) continue;
                            JsonObject m = e.getAsJsonObject();
                            Models.ChatMessage cm = new Models.ChatMessage(
                                    Models.asString(m.get("u"), ""),
                                    Models.asString(m.get("t"), ""));
                            JsonElement ts = m.get("ts");
                            if (ts != null && ts.isJsonPrimitive() && ts.getAsJsonPrimitive().isNumber()) {
                                cm.ts = ts.getAsLong();
                            }
                            messages.add(cm);
                        }
                        messages.sort(Comparator.comparingLong(m -> m.ts));
                        while (messages.size() > MAX_CHAT) messages.remove(0);
                    }
                })));
            }
            case 4 -> {
                if (self.isEmpty()) return;
                async(() -> api.get("requests/" + SocialApi.key(self), (json, err) -> game(() -> {
                    requests.clear();
                    if (json instanceof JsonObject o) requests.addAll(Models.keys(o));
                })));
            }
            default -> { /* Akun tidak perlu refresh */ }
        }
    }

    /** Dipanggil SocialMod setiap tick; polling tiap 3 detik. */
    public void tickPoll() {
        if (tab == 3) return;
        long now = System.currentTimeMillis();
        if (now - lastPoll < POLL_MS) return;
        lastPoll = now;
        refresh();
    }

    private void joinRoom(String room) {
        try {
            voice.join(room, me(), voiceListener());
            VoiceState.join(room);
            muted = false;
            VoiceState.setMuted(false);
            status = "Bergabung: " + room;
        } catch (Throwable t) {
            status = "Gagal join: " + (t.getMessage() == null ? t.toString() : t.getMessage());
            System.err.println("[mojo-social] Gagal join voice: " + t);
        }
    }

    private VoiceEngine.Listener voiceListener() {
        return new VoiceEngine.Listener() {
            @Override
            public void onJoined() {
                game(() -> status = "Voice tersambung.");
            }

            @Override
            public void onError(String message) {
                game(() -> status = message);
            }

            @Override
            public void onSpeaking(Set<String> speakers) {
                game(() -> {
                    speaking.clear();
                    if (speakers != null) {
                        speaking.addAll(speakers);
                        participants.addAll(speakers);
                    }
                    if (!me().isEmpty()) participants.add(me());
                    VoiceState.update(me(), speakers, remoteCount);
                });
            }

            @Override
            public void onRemoteCount(int count) {
                game(() -> remoteCount = count);
            }

            @Override
            public void onParticipants(Set<String> names) {
                game(() -> {
                    participants.clear();
                    if (names != null) participants.addAll(names);
                    if (!me().isEmpty()) participants.add(me());
                });
            }
        };
    }

    private void sendChat() {
        String text = chatBox.getValue() == null ? "" : chatBox.getValue().trim();
        if (text.isEmpty()) return;
        String self = me();
        if (self.isEmpty()) {
            status = "Isi username di tab Akun dulu.";
            return;
        }
        // Gunakan timestamp dari Firebase, bukan jam HP, agar cocok dengan
        // rule "ts == now" milik database MojoExtended.
        JsonObject msg = new JsonObject();
        msg.addProperty("u", self);
        msg.addProperty("t", text);
        JsonObject serverTimestamp = new JsonObject();
        serverTimestamp.addProperty(".sv", "timestamp");
        msg.add("ts", serverTimestamp);
        async(() -> api.put(messagePath() + "/" + System.currentTimeMillis(), msg, (json, err) ->
                game(() -> {
                    if (err != null) status = err;
                    else {
                        chatBox.setValue("");
                        refresh();
                    }
                })));
    }

    /** Nilai field chat (opsional untuk pemanggil luar). */
    public String inputValue() {
        return chatBox == null ? "" : chatBox.getValue();
    }

    // ---- Input ----

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean doubleClick) {
        int mx = (int) e.x();
        int my = (int) e.y();
        if (e.button() == 0) {
            for (int i = 0; i < tabBoxes.size(); i++) {
                if (tabBoxes.get(i).contains(mx, my)) {
                    switchTab(i);
                    return true;
                }
            }
            for (Hitbox b : buttons) {
                if (b.contains(mx, my)) {
                    b.click().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(e, doubleClick);
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        if (e.isEscape()) {
            minecraft.gui.setScreen(null);
            return true;
        }
        if (tab == 2 && e.isConfirmation() && focused(chatBox)) {
            sendChat();
            return true;
        }
        if (!isInputCaptured()) {
            for (int i = 0; i < TABS.length; i++) {
                if (e.key() == InputConstants.KEY_1 + i) {
                    switchTab(i);
                    return true;
                }
            }
        }
        return super.keyPressed(e);
    }

    @Override
    public boolean charTyped(CharacterEvent e) {
        return super.charTyped(e);
    }

    // ---- Render ----

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        super.extractBackground(g, mouseX, mouseY, a);
        g.fill(0, 0, width, CONTENT_TOP - 4, PANEL);
        g.fill(4, CONTENT_TOP, width - 4, height - 4, PANEL);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        super.extractRenderState(g, mouseX, mouseY, a);

        int tw = width / 5;
        for (int i = 0; i < TABS.length; i++) {
            int x = i * tw;
            g.fill(x, TAB_Y, x + tw - 2, TAB_Y + TAB_H, i == tab ? ACCENT : BUTTON);
            g.text(font, TABS[i], x + 6, TAB_Y + 7, i == tab ? PANEL : TEXT, false);
        }
        drawContent(g, mouseX, mouseY);
    }

    private void drawContent(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        switch (tab) {
            case 0 -> {
                g.text(font, "Teman", PAD + 8, CONTENT_TOP + 8, ACCENT, false);
                g.text(font, "Username:", PAD + 4, height - 48, TEXT, false);
                if (friends.isEmpty()) {
                    g.text(font, "Belum ada teman.", PAD + 8, listTop() + 5, TEXT, false);
                }
                for (int i = 0; i < friends.size() && rowVisible(i); i++) {
                    g.text(font, friends.get(i), PAD + 8, rowY(i) + 5, TEXT, false);
                }
                drawButtons(g, mouseX, mouseY);
            }
            case 1 -> {
                g.text(font, "Voice", PAD + 8, CONTENT_TOP + 8, ACCENT, false);
                g.text(font, "Remote: " + remoteCount, width - 160, CONTENT_TOP + 8, TEXT, false);
                if (rooms.isEmpty()) {
                    g.text(font, "Belum ada room aktif.", PAD + 8, listTop() + 5, TEXT, false);
                }
                for (int i = 0; i < rooms.size() && rowVisible(i); i++) {
                    g.text(font, rooms.get(i), PAD + 8, rowY(i) + 5, TEXT, false);
                }
                g.text(font, "Room baru:", PAD + 4, height - 78, TEXT, false);
                int ay = height - 96;
                int ax = PAD + 8;
                int shown = 0;
                for (String p : participants) {
                    if (shown >= 6 || ax + 118 > width - 8) break;
                    drawAvatar(g, p, ax, ay, speaking.contains(p));
                    ax += 118;
                    shown++;
                }
                drawButtons(g, mouseX, mouseY);
            }
            case 2 -> {
                String target = selectedChatFriend.isEmpty() ? "umum" : selectedChatFriend;
                g.text(font, "Chat - " + target, PAD + 8, CONTENT_TOP + 8, ACCENT, false);
                int y = listTop();
                for (Models.ChatMessage m : messages) {
                    if (y + 14 >= height - 44) break;
                    g.text(font, m.u + ": " + m.t, PAD + 8, y, TEXT, false);
                    y += 14;
                }
                g.text(font, "Ketik pesan lalu Enter untuk kirim", PAD + 8, height - 48, ACCENT, false);
            }
            case 3 -> {
                g.text(font, "Akun", PAD + 8, CONTENT_TOP + 8, ACCENT, false);
                g.text(font, "User:", PAD + 8, CONTENT_TOP + 35, TEXT, false);
                g.text(font, "Pass:", PAD + 8, CONTENT_TOP + 63, TEXT, false);
                g.text(font, "DB:", PAD + 8, CONTENT_TOP + 91, TEXT, false);
                String s = status.length() > 70 ? status.substring(0, 70) : status;
                g.text(font, s, PAD + 8, CONTENT_TOP + 146, ACCENT, false);
                drawButtons(g, mouseX, mouseY);
            }
            case 4 -> {
                g.text(font, "Request masuk", PAD + 8, CONTENT_TOP + 8, ACCENT, false);
                if (requests.isEmpty()) {
                    g.text(font, "Tidak ada request.", PAD + 8, listTop() + 5, TEXT, false);
                }
                for (int i = 0; i < requests.size() && rowVisible(i); i++) {
                    g.text(font, requests.get(i), PAD + 8, rowY(i) + 5, TEXT, false);
                }
                drawButtons(g, mouseX, mouseY);
            }
            default -> { }
        }
        if (tab != 3 && !status.isEmpty()) {
            String s = status.length() > 70 ? status.substring(0, 70) : status;
            g.text(font, s, PAD + 8, height - 14, ACCENT, false);
        }
    }

    private void drawButtons(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        for (Hitbox b : buttons) {
            g.fill(b.x(), b.y(), b.x() + b.w(), b.y() + b.h(),
                    b.contains(mouseX, mouseY) ? BUTTON_HOVER : BUTTON);
            g.text(font, b.label(), b.x() + 5, b.y() + 5, ACCENT, false);
        }
    }

    /** Avatar "bulat" disederhanakan: kotak dengan inisial + cincin hijau saat bicara. */
    private void drawAvatar(GuiGraphicsExtractor g, String name, int x, int y, boolean isSpeaking) {
        int size = 24;
        if (isSpeaking) g.fill(x - 2, y - 2, x + size + 2, y + size + 2, GREEN);
        g.fill(x, y, x + size, y + size, BUTTON_HOVER);
        String initial = name.isEmpty() ? "?"
                : String.valueOf(Character.toUpperCase(name.charAt(0)));
        g.text(font, initial, x + 8, y + 7, TEXT, false);
        g.text(font, name, x + size + 6, y + 7, TEXT, false);
    }
}
