# MSI Android (Open Source Wrapper)

Aplikasi Android resmi **PT Membahas Saham Indonesia** yang dibangun secara terbuka (*open source*) menggunakan **Kotlin Native WebView** agar ringan (±2–4 MB) dan dapat diaudit penuh oleh siapa saja.

## Transparansi & Keamanan

- **Hanya 2 Izin Android (`INTERNET` & `POST_NOTIFICATIONS`):** Cek langsung di [`app/src/main/AndroidManifest.xml`](app/src/main/AndroidManifest.xml). Izin notifikasi opsional untuk pemberitahuan pergerakan Indeks (IHSG, IHSC, ASX200, FTSE, DAX, CAC, SPY, QQQ), BTC, dan XAU (naik ≥ 1% / turun ≤ -2%, lalu tiap kelipatan 1%). Aplikasi ini **tidak** meminta izin SMS, Kontak, Lokasi, Kamera, Telepon, atau Accessibility.
- **Tanpa Obfuscation:** Seluruh logika terbuka di [`MainActivity.kt`](app/src/main/java/com/membahassahamindonesia/android/MainActivity.kt) dan [`MarketAlertWorker.kt`](app/src/main/java/com/membahassahamindonesia/android/MarketAlertWorker.kt).
- **Domain Allowlist Ketat:** Hanya memuat halaman HTTPS dari `membahassahamindonesia.com` dan subdomainnya. Tautan luar dibuka di browser bawaan perangkat.
- **Login Google Aman (PKCE):** Menggunakan Chrome Custom Tabs + PKCE melalui `msi-app://auth`.
- **Build Publik Terverifikasi:** Setiap rilis APK di-build langsung oleh [GitHub Actions](.github/workflows/build-apk.yml) lengkap dengan `SHA256SUMS.txt`.

## Verifikasi File APK

Setelah mengunduh `MSI.apk`, Anda dapat mencocokkan checksum SHA-256 dengan `SHA256SUMS.txt` di halaman [Releases](https://github.com/Nedquad12/soy/releases):

```bash
sha256sum MSI.apk
```

## Build Sendiri dari Source

```bash
gradle assembleRelease
```

Hasil APK berada di `app/build/outputs/apk/release/`.
