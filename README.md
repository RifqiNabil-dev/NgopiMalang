# NgopiMalang ☕

Aplikasi mobile berbasis Android untuk menemukan kafe dan *spot* nongkrong di Kota Malang sesuai kebutuhan, suasana (*vibe*), fasilitas (Wi-Fi & colokan listrik), serta kisaran harga. Proyek ini dikembangkan untuk memenuhi tugas akhir mata kuliah **Pengembangan Aplikasi Peranti Bergerak (PAPB)**.

* **Mata Kuliah:** Pengembangan Aplikasi Peranti Bergerak
* **Dosen Pengampu:** Muhammad Aminul Akbar, S.Kom., M.T.
* **Kelompok:** Kelompok Ngopi

## 👥 Tim Pengembang

| No | Nama Lengkap | Penanggung Jawab Fitur | GitHub |
| :---: | :--- | :--- | :--- |
| 1 | **Ossa Amelia Zuhra Lubis** | Fitur 1: Direktori Cafe | [@ossameliaz01](https://github.com/ossameliaz01) |
| 2 | **Shelfina Khayla Anindita** | Fitur 2: Ulasan & Rating Cafe | [@shelfina](https://github.com/shelfina) |
| 3 | **Shananda Putri Aisyah** | Fitur 3: Saved Spot / Bookmark | [@Shanandaputri](https://github.com/Shanandaputri) |
| 4 | **Evia Vinata** | Fitur 4: Kategori Vibe Cafe | [@vinatavi](https://github.com/vinatavi) |
| 5 | **Rifqi Nabil Al Fath** | Fitur 5: Event & Promo Cafe | [@RifqiNabil-dev](https://github.com/RifqiNabil-dev) |

## ✨ Fitur Utama

### Fondasi Bersama (Kelompok)

* **Autentikasi & Sesi:** Login dan Register menggunakan **Supabase Auth**, dengan penyimpanan sesi otomatis di perangkat.
* **Manajemen Profil & Peran:** Halaman profil pengguna (`profiles`) dan pembedaan hak akses **Admin** vs **User** melalui tabel `user_roles` serta *Row-Level Security (RLS)* di Supabase.
* **Beranda (Home):** Menampilkan rekomendasi kafe aktif, pratinjau ulasan terbaru, serta daftar event dan promo terkini secara terintegrasi.

### Fitur Individu

1. **Direktori Cafe** — Menampilkan daftar kafe dalam `LazyVerticalGrid` dengan pencarian, filter Wi-Fi & colokan listrik, detail kafe lengkap (termasuk buka lokasi di aplikasi peta), unggah foto ke **Supabase Storage** (`cafe-photos`), serta CRUD dan pengarsipan kafe khusus Admin.
2. **Ulasan & Rating Cafe** — Menampilkan daftar ulasan dan riwayat ulasan pengguna dalam `LazyColumn`, formulir penilaian bintang 1–5 beserta menu favorit, perhitungan rata-rata rating otomatis melalui *view* `cafes_with_rating`, serta moderasi hapus khusus Admin.
3. **Saved Spot / Bookmark** — Menyimpan kafe favorit ke daftar pribadi pengguna dalam `LazyColumn`, dilengkapi catatan pribadi (*note*) yang bersifat privat per akun.
4. **Kategori Vibe Cafe** — Mengelompokkan kafe berdasarkan suasana (*Nugas/WFC*, *Aesthetic*, *Outdoor*, dll.) menggunakan `TabRow` dan `HorizontalPager`, perhitungan jumlah kafe otomatis lewat *view* `vibes_with_count`, serta CRUD kategori dan relasi kafe oleh Admin.
5. **Event & Promo Cafe** — Menampilkan daftar acara dan promo kafe dengan `LazyColumn` dan `LazyRow` (`FilterChip` kategori & status), pencarian, status waktu otomatis (*Akan datang*, *Berlangsung*, *Selesai*), tautan ke halaman detail kafe terkait, serta CRUD dan pengaturan publikasi/draf khusus Admin.

## 🛠️ Teknologi & Arsitektur

Aplikasi ini dibangun menggunakan arsitektur **MVVM (Model-View-ViewModel)** dengan pengelolaan *state* reaktif berbasis `StateFlow`.

* **Bahasa Pemrograman:** Kotlin `2.0.21`
* **Antarmuka (UI):** Jetpack Compose & Material 3 (Compose BOM `2024.10.01`)
* **Navigasi:** Jetpack Navigation Compose (`2.8.7`)
* **Backend & Basis Data:** Supabase Kotlin SDK `3.0.3` (Auth, Postgrest, Storage)
* **Networking & Serialisasi:** Ktor Client OkHttp `3.0.3` & Kotlinx Serialization JSON
* **Pemuatan Gambar:** Coil Compose `2.7.0`
* **Penyimpanan Sesi Lokal:** Multiplatform Settings `1.1.1`
* **Target SDK:** Minimum SDK `29` (Android 10) · Target/Compile SDK `35`

## 📂 Struktur Proyek

```text
app/src/main/java/com/ngopimalang/app/
├── core/
│   ├── components/     # Komponen UI bersama (CafeCard, EventCard, ReviewCard, AppBottomBar, dll.)
│   ├── data/           # Konfigurasi Supabase.kt & pemetaan galat ApiError.kt
│   ├── model/          # Model domain bersama (Cafe, EventPromo, Review, Vibe)
│   └── navigation/     # AppNavHost.kt & NavRoutes.kt
├── features/
│   ├── auth/           # Login, Register, AuthViewModel, AuthRepository
│   ├── home/           # HomeScreen & HomeCafeViewModel
│   ├── profile/        # ProfileScreen
│   ├── directory/      # Fitur 1 — Direktori Cafe
│   ├── reviews/        # Fitur 2 — Ulasan & Rating
│   ├── bookmark/       # Fitur 3 — Saved Spot / Bookmark
│   ├── vibe/           # Fitur 4 — Kategori Vibe Cafe
│   └── eventpromo/     # Fitur 5 — Event & Promo Cafe
└── ui/theme/           # Tema warna kopi (Light & Dark Mode) dan tipografi
```

## 🚀 Cara Menjalankan Aplikasi (Getting Started)

### 1. Kloning Repositori

```bash
git clone https://github.com/RifqiNabil-dev/NgopiMalang.git
cd NgopiMalang
```

### 2. Buka di Android Studio

Buka **Android Studio**, pilih **Open**, lalu arahkan ke folder `NgopiMalang` hasil kloning.

### 3. Konfigurasi Supabase

Salin berkas `local.properties.example` menjadi `local.properties` di direktori *root* proyek (berkas ini diabaikan oleh Git), lalu tambahkan konfigurasi proyek Supabase Anda:

```properties
sdk.dir=/path/ke/Android/Sdk
SUPABASE_URL=https://your-project-id.supabase.co
SUPABASE_ANON_KEY=your-supabase-anon-key
```

> **Catatan:** Jangan pernah memasukkan *service role key* ke dalam repositori. Aplikasi hanya menggunakan *anon public key* karena keamanan akses data dikontrol oleh *Row-Level Security (RLS)* di Supabase.

### 4. Sync Gradle & Jalankan

1. Klik **Sync Project with Gradle Files** di Android Studio dan tunggu hingga seluruh dependensi selesai diunduh.
2. Pilih Emulator Android (minimal API 29 / Android 10) atau sambungkan perangkat Android fisik dengan *USB Debugging* aktif.
3. Klik tombol **Run (▶)** untuk membangun dan menjalankan aplikasi.

## 📄 Lisensi

Proyek ini dibuat untuk keperluan akademik pada mata kuliah Pengembangan Aplikasi Peranti Bergerak.
