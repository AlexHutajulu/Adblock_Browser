# Threat Model — AdBlock Browser

Dokumen ini memetakan aset yang dilindungi, model ancaman, kontrol mitigasi yang benar-benar terpasang pada baseline kode saat ini, cakupan kriptografi pasca-kuantum (PQC), batasan teknis, serta checklist uji perangkat fisik (`androidTest`).

---

## 1. Aset yang Dilindungi
- **Kredensial Brankas Sandi (`passwords` di Room/SQLCipher `alex_browser_database_encrypted`):** dienkripsi per-field memakai Cascade AEAD (`AES-256-GCM` + `XChaCha20-Poly1305`) dengan DEK 512-bit yang dibungkus amplop hibrida `AQC1`.
- **Kunci Master & Pasangan Kunci Hibrida PQC (`QuantumKeyVault`):** `ML-KEM-1024 + X25519` dan `ML-DSA-87 + Ed25519`, disimpan di `EncryptedSharedPreferences` ber-`MasterKey` Android Keystore (prioritas StrongBox → TEE).
- **Backup Portabel `.pqvault` (`AQP1`):** diekspor dengan `Argon2id` v1.3 + Cascade AEAD (`AQE1`).
- **Integritas Toko Ekstensi & Skrip Kustom:** ditandatangani terpisah dengan `ML-DSA-87 + Ed25519` (domain `alex-extensions-store-v1` dan `alex-custom-js-store-v1`).
- **Log Audit Keamanan (`SecurityLogger`):** rantai hash `SHA3-512` (canonical `packLengthPrefixed`) + tanda tangan ekspor `ML-DSA-87 + Ed25519`.
- **Privasi Sesi & Lalu Lintas Jaringan:** mode Incognito, DoH TLS 1.3 multi-provider, anti-SSRF, `FLAG_SECURE` (`ScreenCaptureGuard`), serta proxy WebView via `ProxyController`.

---

## 2. Model Ancaman & Kontrol Mitigasi

| Ancaman | Mitigasi Utama | File Kunci |
| :--- | :--- | :--- |
| **Harvest Now, Decrypt Later (HNDL)** | KEM hibrida `ML-KEM-1024 + X25519` & tanda tangan hibrida `ML-DSA-87 + Ed25519` pada data istirahat/ekspor; OkHttp internal TLS 1.3 256-bit AEAD; inspeksi dukungan `X25519MLKEM768` / `X25519Kyber768` pada WebView. | `PostQuantumCryptoEngine.kt`, `QuantumTlsHardening.kt` |
| **Akses Fisik / Root / Pencurian File Backup** | `allowBackup="false"`, pengecualian penuh di `data_extraction_rules.xml` & `backup_rules.xml`, SQLCipher AES-256, `EncryptedSharedPreferences` (StrongBox → TEE), kunci biometrik khusus Brankas Sandi, kunci otomatis saat `onStop()`. | `AndroidManifest.xml`, `AppDatabase.kt`, `EncryptedPreferencesManager.kt`, `BiometricLockManager.kt` |
| **Rantai Pasok Ekstensi & ZIP Bomb** | Verifikasi kriptografis tanda tangan **CRX3/CRX2** wajib untuk unduhan Chrome Web Store, penolakan `manifest.json` duplikat/ambigu, batas entri (`6000`) & byte kumulatif teks (`32 MB`)/biner (`20 MB`), badge *Tidak Terverifikasi* + dialog kapabilitas sensitif untuk impor lokal, dan karantina fail-closed bila tanda tangan PQ hilang/rusak. | `ChromeWebStoreSupport.kt`, `BrowserExtensionManager.kt`, `ChromeExtensionsComponents.kt` |
| **Penyalahgunaan Proxy Ekstensi** | Konfirmasi eksplisit pengguna sebelum `chrome.proxy.settings` aktif (peringatan khusus proxy `http` tak terenkripsi), bypass loopback IPv4 & IPv6 (`localhost`, `127.0.0.1`, `::1`, `extension.local`), pembersihan/wipe kredensial saat putus/exit, serta pencocokan host proxy pada `onReceivedHttpAuthRequest`. | `ExtensionProxyManager.kt`, `ChromeExtensionsComponents.kt`, `CustomWebView.kt` |
| **SSRF & Downgrade Jaringan** | Validasi `FilterListManager.isRestrictedAddress` (loopback, RFC1918, CGNAT `100.64.0.0/10`, `169.254.0.0/16`, ULA `fc00::/7`, `fe80::/10`, IPv4-mapped IPv6, multicast), `network_security_config.xml` (`cleartextTrafficPermitted="false"`, CA sistem), `MIXED_CONTENT_NEVER_ALLOW`. | `FilterListManager.kt`, `AdGuardDnsFilter.kt`, `network_security_config.xml`, `CustomWebView.kt` |
| **XSS / Bridge Abuse / Log Injection** | 0 pemanggilan kode `addJavascriptInterface`; seluruh bridge memakai `WebViewCompat.addWebMessageListener` dengan validasi origin persis & `isMainFrame`; `SecurityLogger` memakai `packLengthPrefixed` + escape `\r`/`\n`. | `NativeMessageBridge.kt`, `CustomWebView.kt`, `SecurityLogger.kt` |
| **Tangkapan Layar & Kebocoran Clipboard** | `FLAG_SECURE` default aktif di `MainActivity` dan seluruh dialog Compose; clipboard sensitif diberi `EXTRA_IS_SENSITIVE` (Android 13+) dengan pembersihan otomatis 30 detik berbasis hash `SHA3-512`. | `ScreenCaptureGuard.kt`, `PasswordVaultManager.kt` |

---

## 3. Cakupan PQC Nyata: OkHttp Internal vs Android System WebView
- **Klien OkHttp Internal (`AdGuardDnsFilter`, `AppDownloadManager`, `BrowserExtensionManager`, `FilterListManager`, `TabPersistenceService`):** dikendalikan oleh `QuantumTlsHardening` (mode *Strict* menegakkan TLS 1.3 dengan `TLS_AES_256_GCM_SHA384` dan `TLS_CHACHA20_POLY1305_SHA256`).
- **Navigasi WebView:** tidak dikendalikan oleh OkHttp `ConnectionSpec`. Pertukaran kunci pasca-kuantum (`X25519MLKEM768` pada Chromium 131+, `X25519Kyber768` pada Chromium 124–130) bergantung sepenuhnya pada versi **Android System WebView** perangkat dan dukungan server tujuan.

---

## 4. Batasan Teknis & Rencana Masa Depan
1. **Pembersihan Clipboard 30 Detik:** berjalan via `Handler.postDelayed` di proses aplikasi (*best-effort*); bila OS mematikan proses lebih dulu, clipboard dapat bertahan hingga ditimpa/dibersihkan sistem.
2. **Stabilitas StrongBox OEM:** sebagian driver StrongBox bermasalah saat `EncryptedSharedPreferences.create(...)`; mitigasi retry otomatis ke TEE sudah aktif.
3. **Penandatanganan Lokal (*Non-Publisher*):** tanda tangan `ML-DSA-87 + Ed25519` pada toko ekstensi/skrip/audit mengikat integritas ke kunci perangkat pengguna (bukan sertifikat penerbit eksternal).
4. **Migrasi Format `v2` (`AQE2`/`AQC2`/`AQP2`):** ditunda sebagai rencana refactor tersendiri agar kompatibilitas penuh dengan format `v1` tetap terjaga; evaluasi juga pengurangan ketergantungan pada `androidx.security:security-crypto:1.1.0-alpha06` menuju Android Keystore AEAD langsung pada siklus dependensi mendatang.
5. **DoH Jaringan IPv6-Only:** `AdGuardDnsFilter` saat ini memakai `.includeIPv6(false)` dan `bootstrapIps` IPv4 statis; jaringan IPv6-only tanpa NAT64/DNS64 dapat gagal melakukan prefetch DoH (aplikasi tetap *fail-open* pada request pertama agar browsing tidak berhenti).

---

## 5. Checklist Uji Perangkat Fisik (`androidTest` / QA Manual)
- [ ] **StrongBox / TEE:** verifikasi status `quantumPosture.isStrongBoxBacked` pada perangkat dengan dan tanpa chip StrongBox, serta uji pemulihan setelah Keystore sementara gagal.
- [ ] **SQLCipher `.so`:** verifikasi buka/tulis/migrasi `alex_browser_database_encrypted` pada arsitektur `arm64-v8a` dan `armeabi-v7a` dengan build release (`isMinifyEnabled = true`).
- [ ] **`BiometricPrompt`:** uji sidik jari/kredensial perangkat untuk membuka & mengunci ulang Brankas Sandi, plus verifikasi kunci otomatis saat aplikasi berpindah ke latar belakang.
- [ ] **`ProxyController` & Autentikasi Proxy:** uji ekstensi VPN/proxy (`fixed_servers` & `pac_script`), konfirmasi dialog pengguna (termasuk peringatan `http`), bypass `::1`, dan penghapusan kredensial saat diputus.
- [ ] **`FLAG_SECURE`:** verifikasi tangkapan layar/rekaman layar diblokir saat toggle mati (Activity, Dialog Brankas, Dialog Backup, Popup Ekstensi) dan diizinkan saat toggle hidup.
- [ ] **Mode Pesawat / DoH IPv6:** uji navigasi saat jaringan offline, perubahan provider DoH (termasuk `ADGUARD_FAMILY` & `CUSTOM`), serta perilaku *fail-open* pada jaringan IPv6-only.
- [ ] **Audit Kriptografi Independen:** tinjauan eksternal terhadap konstruksi combiner KEM, Cascade AEAD, parser protobuf CRX3, dan rantai audit `SecurityLogger`.
