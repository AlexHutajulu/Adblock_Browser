# AdBlock Browser

**AdBlock Browser** adalah peramban Android modern berbasis **Kotlin, Jetpack Compose, Android WebView, dan Room/SQLCipher** yang dirancang untuk **pemblokiran iklan dan pelacak berlapis**, **privasi jaringan**, **keamanan data lokal berstandar pasca-kuantum**, serta **kenyamanan penggunaan harian** di ponsel maupun tablet.

---

## Fitur Utama

### 1. Pemblokiran Iklan, Pelacak & Blacklist Tautan Manual
- **Blacklist Tautan Manual (`LinkBlacklistMatcher`):** Salin dan tempel tautan iklan atau domain untuk diblokir otomatis. Mendukung mode **Tautan ini** (membersihkan parameter pelacakan acak agar iklan tetap terblokir) maupun **Seluruh domain** (`*.domain`), dilengkapi tombol tempel 1-ketuk dari papan klip, pratinjau aturan, pencarian, serta opsi cepat **Blokir tautan/domain** saat menekan lama tautan di halaman web. Pemblokiran berlaku di address bar, klik tautan, pop-up, redirect, iframe, dan subresource.
- **Mesin AdShield Berlapis:** Pemblokiran jaringan bergaya ABP/uBO, penyembunyian elemen kosmetik CSS, perlindungan redirect/pop-up mencurigakan, serta mode perlindungan **Nonaktif / Seimbang / Agresif**.
- **Manajer Aturan AdShield (4 Tab):** Kelola **Blacklist Tautan**, **Whitelist** situs pengecualian, **Element Zapper** lintas domain, dan **Filter Kustom ABP/uBO** dalam satu tempat.
- **Multi-Provider DNS-over-HTTPS (DoH) TLS 1.3:** Mendukung **AdGuard DNS (Bawaan)**, **AdGuard Family**, **Cloudflare Security (1.1.1.2)**, **Quad9 (9.9.9.9)**, **Mullvad Adblock DNS**, serta **Server DoH HTTPS Kustom** dengan pembersihan cache DNS otomatis saat berpindah provider.

### 2. Keamanan Data Lokal & Brankas Sandi
- **Kriptografi Hibrida Pasca-Kuantum:** Menggabungkan standar pasca-kuantum (**ML-KEM-1024**, **ML-DSA-87**) dengan kriptografi klasik (**X25519**, **Ed25519**, **AES-256-GCM**, **XChaCha20-Poly1305**, **Argon2id**, dan **SHA3-512**) di atas Android Keystore (StrongBox/TEE) serta database lokal terenkripsi SQLCipher.
- **Brankas Sandi Pasca-Kuantum:** Penyimpanan kredensial terenkripsi per-entri, pengisian otomatis langsung ke halaman yang cocok origin-nya, generator sandi acak (12-64 karakter), clipboard sensitif dengan pembersihan otomatis, serta **Kunci Biometrik** khusus Brankas.
- **Cadangan Terenkripsi Portabel (`.pqvault`):** Ekspor dan impor bookmark, tautan cepat, whitelist, dan opsional kredensial sandi menggunakan passphrase pilihan pengguna melalui Android Storage Access Framework (SAF).
- **Perlindungan Privasi:** Tab Samaran (Incognito) terisolasi, pemblokiran cookie pihak ketiga, perlindungan kebocoran WebRTC, mode HTTPS-Only, deteksi situs mencurigakan, serta pengaturan fleksibel untuk izin tangkapan layar.

### 3. Dukungan Ekstensi Chrome Web Store
- **Pemasangan Ekstensi `.crx` & `.zip`:** Mendukung pemasangan langsung 1-ketuk dari halaman detail Chrome Web Store maupun impor file lokal (`.crx` CRX2/CRX3 dan `.zip`).
- **Kompatibilitas Manifest V2/V3:** Memuat `content_scripts` (JS/CSS), aturan kecocokan URL, lokalisasi `_locales`, dialog popup ekstensi, serta runtime `chrome.runtime`, `chrome.i18n`, dan `chrome.storage.local` terisolasi.

### 4. Produktivitas, Media & Antarmuka Adaptif
- **Antarmuka Mobile-First Responsif:** Desain bersih untuk satu tangan dengan tata letak adaptif **Mobile / Tablet / Desktop**, tema dinamis Material 3 + 6 preset aksen warna, serta dukungan penuh **Bahasa Indonesia dan Bahasa Inggris**.
- **Manajemen Tab Lanjutan:** Pin Tab, Grup Tab, Pencarian Tab, Duplikat Tab, dan hibernasi tab latar belakang untuk menghemat RAM.
- **Media & Unduhan:** Pemutaran media latar belakang dengan kontrol jeda yang akurat, deteksi dukungan hardware nyata untuk **Dolby Atmos & Dolby Vision** (hanya mengaktifkan fitur yang benar-benar didukung perangkat), akselerasi unduhan paralel (`1x`-`8x`), serta Mode Hemat Data (`Save-Data: on`).
- **Alat Harian & Pengembang:** Simpan PDF/Cetak, Daftar Bacaan Offline, Omnibox **Tempel & Buka** dengan pengalih mesin pencari cepat, Custom JS Studio, dan DevTools bawaan (Console, Network, Elements).

---

## Struktur Proyek

```text
app/src/main/java/
├── com/example/
│   ├── MainActivity.kt          # Entry point, lifecycle & kebijakan keamanan layar
│   ├── crypto/                  # Kriptografi pasca-kuantum, key vault, backup .pqvault & TLS hardening
│   ├── data/                    # Database lokal Room/SQLCipher (History, Bookmark, Download, Password)
│   ├── devtools/                # Console, Network inspector & Elements picker
│   ├── manager/                 # LinkBlacklistMatcher, ChromeWebStoreSupport, PasswordVaultManager,
│   │                            # BiometricLockManager, FilterListManager, AbpRuleEngine, DolbyMediaEngine,
│   │                            # PageExportManager, SettingsManager, SecurityGuardEngine, dll.
│   └── ui/
│       ├── components/          # CustomWebView, AdShieldSettingsDialogs, PasswordVaultDialog,
│       │                        # QuantumBackupDialogs, ChromeExtensionsComponents, DolbyControlDialog, dll.
│       ├── screens/             # BrowserScreen, HomeScreen, SettingsScreen, SplashScreen
│       ├── theme/               # Material 3 Dynamic Color, Preset Aksen & Breakpoint Responsif
│       └── viewmodel/           # BrowserViewModel (state reaktif seluruh fitur)
└── com/yourbrowser/adblock/     # AdBlockWebViewClient, AdGuardDnsFilter (DoH), CleanAdEngine, HeuristicsEngine
```

---

## Persyaratan & Cara Menjalankan

### Prasyarat
- **Android Studio** terbaru dengan **JDK 21** dan Android Gradle Plugin 9.x
- **Android SDK:** `minSdk 24` (Android 7.0) · `targetSdk 36` · `compileSdk 36.1`

### Build Lokal
1. Clone repositori:
   ```bash
   git clone https://github.com/AlexHutajulu/Adblock_Browser.git
   cd Adblock_Browser
   ```
2. Buka proyek di **Android Studio** dan tunggu Gradle Sync selesai.
3. Bangun atau jalankan aplikasi:
   ```bash
   ./gradlew assembleDebug
   ```

### Pengujian & Pemeriksaan Kualitas
```bash
# Menjalankan seluruh unit test
./gradlew testDebugUnitTest --stacktrace

# Pemeriksaan kepatuhan lisensi dan string UI
bash scripts/license_check.sh
bash scripts/check_hardcoded_strings.sh
```

---

## Transparansi Privasi & Koneksi Jaringan

AdBlock Browser **tidak menyertakan SDK analitik maupun telemetri pihak ketiga**. Koneksi jaringan keluar hanya terjadi untuk:
1. **Navigasi & Pencarian Pengguna:** Situs yang dibuka dan kueri ke mesin pencari yang dipilih pengguna.
2. **Resolusi DNS-over-HTTPS (DoH):** Hanya ke provider DoH yang dipilih pengguna (dapat diganti atau dinonaktifkan kapan saja di Pengaturan).
3. **Android Safe Browsing:** Verifikasi keamanan URL bawaan Android WebView.
4. **Unduhan & Ekstensi Atas Permintaan Pengguna:** Hanya dijalankan saat diminta secara eksplisit oleh pengguna. Daftar filter dasar dibundel lokal di dalam aplikasi.

---

## Pengembang & Atribusi

- **Developed by Alex Hutajulu** ([@AlexHutajulu](https://github.com/AlexHutajulu))
- Informasi atribusi dan kepatuhan lisensi pihak ketiga tersedia di [ATRIBUSI.md](ATRIBUSI.md).
