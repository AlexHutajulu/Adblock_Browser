# AdBlock Browser (Alex Browser)

**AdBlock Browser (Alex Browser)** adalah peramban Android modern berbasis **Kotlin + Jetpack Compose + WebView + Room/SQLCipher** yang dirancang dengan fokus utama pada **pemblokiran iklan & pelacak berlapis**, **kriptografi hibrida pasca-kuantum (NIST FIPS 203/204 & CNSA 2.0)**, **privasi jaringan**, serta **produktivitas harian** di layar ponsel maupun tablet/desktop.

---

## Ringkasan Fitur Utama

### 1. Keamanan & Kriptografi Pasca-Kuantum (`com.example.crypto`)
Dibangun di atas Bouncy Castle (`bcprov-jdk18on`) dan Android Keystore (**StrongBox / TEE**) untuk melindungi data lokal dari serangan klasik maupun ancaman komputer kuantum (*Harvest-Now-Decrypt-Later*):
- **Hybrid Key Encapsulation (`ML-KEM-1024 + X25519`):** Menggabungkan rahasia pasca-kuantum dan klasik menggunakan `HKDF-SHA3-512` berpemisah domain untuk membungkus passphrase database dan kunci brankas.
- **Hybrid Digital Signatures (`ML-DSA-87 + Ed25519`):** Menandatangani dan memverifikasi integritas amplop kunci, ekstensi terpasang, skrip JS kustom, serta ekspor log audit keamanan berantai `SHA3-512`. Skrip atau ekstensi yang dimodifikasi otomatis dikarantina.
- **Cascade AEAD (`AES-256-GCM + XChaCha20-Poly1305`):** Enkripsi dua lapis independen dengan kunci simetris ≥ 256-bit dan hash 512-bit (`SHA3-512` / `Argon2id v1.3`) beserta *explicit memory zeroization*.
- **Quantum-Ready Transport (`QuantumTlsHardening`):** Klien jaringan internal (DoH, unduhan, ekstensi) memaksa **TLS 1.3** dengan cipher AEAD 256-bit *forward-secret*, serta menampilkan status dukungan PQ TLS (`X25519MLKEM768` / `X25519Kyber768`) dari Android System WebView di layar Pengaturan.
- **Database Terenkripsi SQLCipher (`Room v3`) & Pemulihan Non-Destruktif:** Riwayat, bookmark, unduhan, dan kredensial brankas disimpan pada database SQLCipher 256-bit (`alex_browser_database_encrypted`). Jika Keystore perangkat mengalami gangguan sementara, aplikasi tidak pernah menghapus file database secara diam-diam dan beralih aman ke mode memori sementara sambil menampilkan status sebenarnya.

### 2. Brankas Sandi Pasca-Kuantum, Biometric Lock & Backup `.alexvault`
- **Brankas Sandi Berlapis (`PasswordVaultManager`):** Setiap sandi dan catatan dienkripsi per-baris dengan Cascade AEAD terikat AAD `(id, origin, username, field)` menggunakan Vault DEK 512-bit yang dibungkus `QuantumKeyVault` — mendukung rotasi kunci pasca-kuantum O(1) secara atomik tanpa lockout.
- **Generator Sandi CSPRNG & Skor Entropi:** Membuat sandi kuat 12–64 karakter dengan `SecureRandom` + Fisher-Yates shuffle dan indikator kekuatan hingga tingkat *Quantum-Grade*.
- **Clipboard Aman & Anti-Screenshot:** Salinan sandi ditandai `ClipDescription.EXTRA_IS_SENSITIVE` (Android 13+) dengan pembersihan otomatis 30 detik, dan seluruh dialog Brankas & Backup memaksa `SecureFlagPolicy.SecureOn`.
- **Biometric Lock Khusus Brankas Sandi (`BiometricLockManager`):** Mendukung sidik jari/wajah/PIN perangkat (`BIOMETRIC_STRONG` di API 30+, `BIOMETRIC_WEAK or DEVICE_CREDENTIAL` di API 24–29) dengan penguncian otomatis saat aplikasi masuk latar belakang (`onStop`).
- **Backup Terenkripsi Portabel (`.alexvault` / `AQP1`) & Ekspor Audit `ML-DSA-87`:** Ekspor/impor Bookmark, Tautan Cepat, Whitelist AdBlock, dan opsional kredensial sandi menggunakan `Argon2id v1.3 + Cascade AEAD` via Android Storage Access Framework (SAF) dengan pemulihan *non-destructive merge* dan sanitasi URL.

### 3. Mesin AdShield Pro & Privasi Jaringan
- **Pemblokir Iklan 4 Lapis (`com.yourbrowser.adblock` & `AbpRuleEngine`):** Pemblokiran jaringan ABP/uBO, penyembunyian kosmetik CSS (`CosmeticFilterInjector` & `DocumentStartCosmetics`), `ScriptletEngine`, `HeuristicsEngine`, dan perlindungan anti-redirect/popup.
- **Multi-Provider DNS-over-HTTPS (DoH) TLS 1.3 (`AdGuardDnsFilter`):**
  - Preset dengan bootstrap IP terpin: **AdGuard DNS (Default)**, **AdGuard Family**, **Cloudflare Security (1.1.1.2)**, **Quad9 (9.9.9.9)**, dan **Mullvad Adblock DNS**.
  - **Custom DoH HTTPS:** Mendukung server DoH pribadi (NextDNS, ControlD, dll.) dengan validasi anti-SSRF, `followRedirects(false)`, `FilterListManager.SAFE_PUBLIC_DNS`, dan penghapusan cache DNS otomatis saat berganti provider.
- **Manajer Aturan AdShield 3-Tab (`AdShieldRulesDialog`):** Kelola daftar situs **Whitelist**, tinjau/hapus selektor CSS **Element Zapper** lintas domain, dan tambah/hapus **Filter Kustom ABP/uBO** yang langsung aktif pada mesin AdBlock dengan sanitasi selektor kosmetik.
- **Isolasi Tab Samaran (Incognito) & Anti-Fingerprinting:** Tidak menyimpan riwayat/tab ke disk, memblokir cookie pihak ketiga, membungkus API WebRTC & anti-fingerprinting pada `onPageStarted`, dan memblokir penyimpanan offline pada sesi Incognito.

### 4. Produktivitas Browser, Media & Developer Tools
- **Manajemen Tab Modern:** **Pin Tab** (terlindung saat *Tutup Tab Tidak Disematkan* / *Tutup Tab Lain*), **Grup Tab**, **Cari Tab**, **Duplikat Tab**, hibernasi RAM untuk tab tidak aktif, dan mode tata letak adaptif **Mobile / Tablet / Desktop (Viewport 1280p + Zoom)**.
- **Simpan PDF / Cetak & Daftar Bacaan Offline (`PageExportManager`):** Cetak atau simpan halaman sebagai PDF via Android `PrintManager`, serta simpan artikel ke **Daftar Bacaan Offline** (pembaca teks native Compose tanpa melonggarkan `WebView.allowFileAccess = false`, plus arsip `.mht` opsional).
- **Omnibox Pintar:** **Tempel & Buka (*Paste & Go*)** ter-sanitasi (hanya membaca clipboard atas klik pengguna dan memblokir skema `javascript:`/`file:`/`data:`/`intent:`) serta **Switch Cepat Mesin Pencari** (Google, DuckDuckGo, Brave Search, Bing, Startpage, Ecosia, Yahoo, Yandex) di Mobile dan Desktop.
- **Fitur Lanjutan:** WebExtensions Hub, Custom JS Toolbar Studio, DevTools bawaan (Console, Network, Elements), pemutaran latar belakang, akselerasi unduhan multi-thread, dukungan **Dolby Atmos & Dolby Vision**, tema dinamis Material 3 + 6 preset warna aksen, dan lokalisasi penuh **Bahasa Indonesia & Inggris**.

---

## Struktur Proyek

```text
app/src/main/java/
├── com/example/
│   ├── MainActivity.kt               # Entry point, lifecycle auto-lock & inisialisasi keamanan
│   ├── crypto/                       # PostQuantumCryptoEngine, QuantumKeyVault, QuantumBackupManager, QuantumTlsHardening
│   ├── data/                         # Room v3 (AppDatabase, History, Bookmark, Download, PasswordItem/DAO)
│   ├── devtools/                     # Console, Network inspector, JS bridge & sanitizer
│   ├── manager/                      # PasswordVaultManager, BiometricLockManager, FilterListManager,
│   │                                 # AbpRuleEngine, PageExportManager, SettingsManager, SecurityGuardEngine, SecurityLogger, dll.
│   └── ui/
│       ├── components/               # CustomWebView, PasswordVaultDialog, QuantumBackupDialogs,
│       │                             # AdShieldSettingsDialogs, TabAndReadingDialogs, DownloadsDialog, DevToolsUI, dll.
│       ├── screens/                  # BrowserScreen, HomeScreen, SettingsScreen, SplashScreen
│       ├── theme/                    # Material 3 Dynamic Color, Preset Aksen & Tipografi
│       └── viewmodel/                # BrowserViewModel (StateFlow reaktif seluruh fitur)
└── com/yourbrowser/adblock/          # AdBlockWebViewClient, AdGuardDnsFilter (Multi-DoH), CleanAdEngine, HeuristicsEngine
```

---

## Persyaratan & Cara Menjalankan

### Prasyarat
- **Android Studio** (versi terbaru dengan AGP 9.x / Kotlin & Java 11+)
- **Android SDK:** `minSdk 24` (Android 7.0) · `targetSdk 36` · `compileSdk 36.1`

### Menjalankan Secara Lokal
1. Clone repositori ini:
   ```bash
   git clone https://github.com/AlexHutajulu/Adblock_Browser.git
   cd Adblock_Browser
   ```
2. Buka direktori proyek di **Android Studio** dan tunggu proses Gradle Sync selesai.
3. Jalankan varian `debug` pada emulator atau perangkat Android fisik, atau bangun lewat terminal:
   ```bash
   ./gradlew assembleDebug
   ```

### Pengujian & Pemeriksaan Kualitas
```bash
# Jalankan seluruh unit test JUnit / Robolectric
./gradlew testDebugUnitTest --stacktrace

# Pemeriksaan kepatuhan lisensi & string hardcoded
bash scripts/license_check.sh
bash scripts/check_hardcoded_strings.sh
```

---

## Release Signing & Play App Signing

- **Upload Key vs. App Signing Key:** Build rilis lokal atau CI (`assembleRelease` / `bundleRelease`) ditandatangani menggunakan **upload key** melalui variabel lingkungan `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_ALIAS`, dan `KEY_PASSWORD`. Saat didistribusikan melalui Google Play, **Play App Signing** memverifikasi tanda tangan upload dan menandatangani ulang APK/AAB distribusi dengan *app-signing key* produksi.
- **Keamanan Kredensial:** Jangan pernah melakukan commit file `.jks` / `.keystore`, `.env`, atau sandi signing ke repositori Git.

---

## Transparansi Privasi, Keamanan & Koneksi Jaringan

### 1. Isolasi Tab Samaran & Batasan Android WebView
- Tab Samaran tidak pernah menyimpan riwayat ke Room atau `SharedPreferences`, memaksa `WebSettings.LOAD_NO_CACHE`, menonaktifkan `domStorageEnabled` persisten, dan menyuntikkan penyimpanan sementara di memori.
- Cookie pihak ketiga diblokir tanpa syarat pada seluruh Tab Samaran dan pada mode Privacy Shield `STRICT`.
- Karena Android System `WebView` berbagi satu `CookieManager` per proses aplikasi, pembersihan cookie sesi global otomatis saat semua Tab Samaran ditutup hanya dijalankan bila tidak ada Tab Reguler aktif yang terbuka agar sesi login tab reguler tidak terputus. Penghapusan penuh cookie & data situs tersedia kapan saja melalui **Pengaturan → Hapus Data Penjelajahan**.

### 2. Koneksi Jaringan Keluar
AdBlock Browser **tidak menyertakan SDK analitik atau telemetri pihak ketiga**. Koneksi jaringan keluar hanya terjadi untuk:
1. **Navigasi & Pencarian Pengguna:** Situs yang dibuka pengguna dan kueri ke mesin pencari pilihan pengguna.
2. **Resolusi DNS-over-HTTPS (DoH):** Hanya ke provider DoH yang dipilih pengguna (default: AdGuard DNS, dapat diubah ke AdGuard Family, Cloudflare Security, Quad9, Mullvad Adblock, Custom HTTPS, atau dimatikan).
3. **Android Safe Browsing:** Verifikasi keamanan URL bawaan Android WebView (`safeBrowsingEnabled = true`).
4. **Unduhan & Ekstensi Atas Permintaan Pengguna:** File atau skrip HTTPS yang secara eksplisit diminta pengguna, dilindungi validasi anti-SSRF (`FilterListManager.SAFE_PUBLIC_DNS`), blokir downgrade HTTPS, dan `CacheControl.FORCE_NETWORK`. Daftar filter bawaan dibundel secara lokal (`assets/adblock/fallback.txt`) untuk menjaga kepatuhan lisensi (`ATRIBUSI.md`).

---

## Kontributor & Kolaborasi AI

| Kontributor | Peran & Kontribusi Utama |
| --- | --- |
| **Alex Hutajulu** ([@AlexHutajulu](https://github.com/AlexHutajulu)) | Pemilik Proyek, Pengembang Utama, Desain Produk & Pemeliharaan Rilis |
| **Google Antigravity** *(Google DeepMind — Agentic AI Coding Assistant)* | Arsitektur & implementasi Kriptografi Hibrida Pasca-Kuantum (`ML-KEM-1024 + X25519`, `ML-DSA-87 + Ed25519`, `Cascade AEAD`, `QuantumTlsHardening`), Audit Keamanan & Remediasi (`SECURITY-AUDIT-REPORT.md`), Brankas Sandi Pasca-Kuantum & Biometric Lock, Backup `.alexvault` (`AQP1`) & Ekspor Log Audit, Multi-Provider DoH TLS 1.3, Manajer Aturan AdShield (Whitelist, Zapper, Filter ABP Kustom), Manajemen Tab Pro, Simpan PDF/Print & Daftar Bacaan Offline, Omnibox Paste & Go + Quick Search Switcher, Lokalisasi 100% ID/EN, Unit Tests, serta Konfigurasi CI |

Daftar lengkap kolaborasi asisten AI (termasuk **Google Gemini**, **Anthropic Claude**, **OpenAI ChatGPT**, dan **Meta Muse**) serta pernyataan bebas lisensi pihak ketiga dapat dilihat pada [ATRIBUSI.md](ATRIBUSI.md).

