# Keystore bersama: agar klien "dikenali" Overlay Calc

Provider Brankas dilindungi permission bertipe `signature`:

```
com.emrobinso.overlaycalc.permission.ACCESS_VAULT   (protectionLevel = signature)
```

Android hanya memberikan permission ini ke aplikasi yang **ditandatangani dengan sertifikat yang sama**
dengan Overlay Calc. Jadi aplikasi klien dikenali bukan lewat nama paket, melainkan lewat keystore.

## Sidik jari keystore Overlay Calc (debug.keystore di repo)

```
Owner : CN=Android Debug, O=Android, C=US
Alias : androiddebugkey   Sandi store/key: android
SHA-256: 9E:06:28:B2:79:E6:C9:44:F9:76:D4:77:E5:A9:7C:43:46:A1:12:E9:F7:38:88:1C:01:67:89:72:A3:2C:AF:3A
SHA-1  : 77:EE:75:4F:C0:C4:B5:AE:BE:91:41:EE:CB:E5:4C:66:25:2F:F8:83
```

## Langkah di aplikasi klien

1. Salin berkas `app/debug.keystore` dari repo Overlay Calc ke `app/debug.keystore` di repo aplikasi klien.
2. Di `app/build.gradle.kts` klien:

```kotlin
android {
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        // jika klien juga membangun varian rilis dan ingin akses Brankas:
        release { signingConfig = signingConfigs.getByName("debug") }
    }
}
```

3. GitHub Actions: tidak perlu langkah tambahan. Keystore sudah ada di repo, dan `assembleDebug` otomatis
   memakainya.
4. Pasang Overlay Calc lebih dulu, lalu aplikasi klien (urutan ini menghindari masalah pemberian permission).

## Memeriksa bahwa tanda tangan sama

Pada APK hasil build (dengan Android SDK build-tools):

```
apksigner verify --print-certs app-debug.apk
```

atau dengan keytool pada keystore:

```
keytool -list -v -keystore app/debug.keystore -storepass android -alias androiddebugkey
```

SHA-256 di keluaran harus sama dengan nilai di atas. Jika berbeda, klien akan gagal.

## Gejala dan penyebab

| Gejala | Penyebab | Solusi |
|---|---|---|
| `SecurityException: Permission Denial ... ACCESS_VAULT` | Tanda tangan beda, atau permission belum dideklarasikan | Samakan keystore, tambah `<uses-permission>` |
| `query()` mengembalikan `null` atau provider tidak ditemukan | Overlay Calc belum terpasang, atau `<queries>` belum ada | Pasang Overlay Calc, tambah `<queries>` |
| Instal klien gagal karena tanda tangan berbeda dengan versi lama | Klien lama dipasang dengan keystore lain | Uninstall klien lama sekali, lalu pasang lagi |

## Keamanan

- `debug.keystore` bersifat publik di repo ini (sandi `android`). Itu cukup untuk pemakaian pribadi di HP sendiri,
  tetapi siapa pun yang memegang berkas ini bisa membuat APK yang lolos permission `signature`.
  **Per 3 Des 2026 repo ini bersifat PUBLIK**, jadi keystore ini terbuka untuk semua orang. Segera jadikan repo
  privat (GitHub → Settings → Danger Zone → Change visibility), atau pakai keystore rilis sendiri (lihat di bawah).
- Untuk pemakaian yang lebih serius, buat keystore rilis sendiri (simpan di GitHub Secrets, jangan di repo),
  tanda tangani Overlay Calc dan semua aplikasi klien dengan keystore itu. Perubahan keystore Overlay Calc
  mengharuskan uninstall sekali karena tanda tangan berubah.
