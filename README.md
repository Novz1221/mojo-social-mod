# Mojo Social

Mod Fabric **client-side** untuk Minecraft Java **26.3** yang membawa fitur sosial dari Mojo-Extended ke dalam game: daftar teman, request teman, chat, dan voice room. Ditujukan untuk launcher Android (Mojo/Pojav), tapi kodenya tidak memanggil API Android sama sekali.

## Fitur

- Akun: daftar/masuk dengan username + password (PBKDF2, hash tersimpan di database, password asli tidak dikirim)
- Teman: daftar, kirim request, terima request, hapus teman
- Chat: room `umum`, pesan disimpan di Firebase Realtime Database
- Voice: buat/gabung room, mute, indikator siapa yang sedang bicara (lingkaran hijau)
- Panel di dalam game, dibuka dengan tombol **G** (bisa diubah di Options → Controls → Key Binds → Mojo Social)

## Cara pakai di Android

1. Install **Fabric Loader 0.19.5** untuk Minecraft 26.3 di launcher.
2. Install **Fabric API** `0.161.0+26.3`.
3. Masukkan `mojo-social-mod-*.jar` ke folder `mods`.
4. **Voice wajib:** tambahkan juga [Android Audio Shim](https://github.com/Hhhrty2/android-audio-shim) ke folder `mods`. Mod ini menyediakan `javax.sound.sampled` (mic + speaker) di JVM Android lewat AAudio/OpenSL ES. Tanpa itu, voice akan gagal dengan pesan "Audio tidak tersedia".
5. Berikan izin **RECORD_AUDIO** ke launcher.
6. Semua pemain harus memakai URL database Firebase yang sama.

Persyaratan voice: Android 8.0+, arm64-v8a.

## Database

Mod ini memakai Firebase Realtime Database lewat REST API (tanpa Firebase SDK). Bisa pakai database bawaan atau membuat sendiri mengikuti `SOSIAL_SETUP.md` di repo Mojo-Extended. URL bisa diganti dari tab **Akun** → field database → **Simpan**.

Skema path yang dipakai: `users`, `devices`, `friends`, `requests`, `messages`, `rooms`, `voice`.

## Build

Build berjalan di GitHub Actions (JDK 25 + Gradle 9.7.1 lewat wrapper). Untuk build lokal:

```bash
./gradlew build
```

Jar hasil ada di `build/libs/`.

## Batasan

- Voice masih P2P langsung antar perangkat. Jaringan seluler dengan NAT ketat bisa gagal; relay UDP belum disertakan.
- Hanya Minecraft 26.3 + Fabric. Tidak untuk Bedrock, tidak untuk loader lain.
- Avatar ditampilkan sebagai inisial berwarna, bukan gambar full.
