# Client Kit: memakai Brankas Overlay Calc dari aplikasi lain

Folder ini berisi semua yang dibutuhkan aplikasi Kotlin milik sendiri (paket apa pun) untuk memakai data
Brankas Overlay Calc: gambar, video, audio, dokumen.

| File | Isi |
|---|---|
| `README.md` | Ringkasan dan langkah cepat (file ini) |
| `KEYSTORE.md` | Cara membuat aplikasi klien memakai keystore yang sama, dan cara memeriksanya |
| `VaultClient.kt` | Kelas siap salin ke aplikasi klien (daftar, baca, thumbnail, tulis, tambah, hapus) |
| `AndroidManifest-snippet.xml` | Potongan manifest yang wajib ada di aplikasi klien |
| `CLAUDE.md` | Salin ke root repo aplikasi klien supaya asisten AI langsung paham konteksnya |

Dokumentasi API lengkap: [../docs/VAULT_API.md](../docs/VAULT_API.md).
Prompt siap tempel untuk menambah fitur "Buka dari Brankas": [../docs/PROMPT_CLIENT_BUKA_DARI_BRANKAS.md](../docs/PROMPT_CLIENT_BUKA_DARI_BRANKAS.md).

## Langkah cepat

1. **Keystore sama.** Salin `app/debug.keystore` dari repo Overlay Calc ke aplikasi klien dan pakai sebagai
   `signingConfigs.debug` (lihat `KEYSTORE.md`). Tanpa ini Android menolak akses dengan `SecurityException`.
2. **Manifest.** Tambahkan isi `AndroidManifest-snippet.xml` ke manifest aplikasi klien.
3. **Kode.** Salin `VaultClient.kt` ke aplikasi klien, ganti baris `package` di atasnya.
4. **Pasang.** Pasang Overlay Calc lebih dulu, baru aplikasi klien.
5. **Pakai.**

```kotlin
val vault = VaultClient(context)
if (!vault.isAvailable()) { /* Overlay Calc belum terpasang atau tanda tangan berbeda */ }

val videos = vault.list(type = "video", sort = "added_desc", limit = 50)   // di thread background
val bmp = vault.loadThumbnail(videos[0].uri, 256)                          // thumbnail
vault.openInputStream(videos[0].uri)?.use { /* baca */ }

// Paginasi, filter, dan folder virtual (butuh Overlay Calc v2.9 ke atas)
val page = vault.page(VaultQuery(type = "image", sort = "name", page = 0, pageSize = 50))
// page.items, page.total, page.pageCount
val facets = vault.facets()            // sumber, koleksi, tag, tipe, bulan beserta jumlahnya
val th = vault.thumbnailCached(page.items[0], 256)   // thumbnail dari Brankas + cache LRU
vault.overwrite(imageUri) { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out) }
```

## Yang bisa dan tidak bisa diakses

- Bisa: isi Brankas (file, atribut sumber, tag, koleksi, favorit), tambah/ganti nama/hapus file.
- Tidak bisa: Sampah, Klip, Catatan, tab Sinkron.
- Tidak butuh izin storage di aplikasi klien.
- Semua panggilan I/O harus di thread background.
