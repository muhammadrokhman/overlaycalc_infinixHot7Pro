# Panduan untuk asisten AI: memakai Brankas Overlay Calc

(Salin file ini ke root repo aplikasi klien sebagai `CLAUDE.md`.)

Aplikasi ini adalah **klien** dari aplikasi Overlay Calc (`com.emrobinso.overlaycalc`), milik pengguna yang sama.
Data gambar, video, audio, dan dokumen disimpan di "Brankas" Overlay Calc dan dibuka lewat ContentProvider.

## Fakta yang harus dipegang

- Authority: `com.emrobinso.overlaycalc.vault`; URI daftar: `content://com.emrobinso.overlaycalc.vault/files`.
- Permission `com.emrobinso.overlaycalc.permission.ACCESS_VAULT` bertipe `signature`. Aplikasi ini **harus**
  ditandatangani keystore yang sama dengan Overlay Calc (`app/debug.keystore`, alias `androiddebugkey`,
  sandi `android`). Jangan mengganti keystore, jangan membuat keystore baru.
- Manifest wajib memuat `<uses-permission>` ACCESS_VAULT dan `<queries><provider ... /></queries>`.
- Tidak boleh meminta izin storage untuk Brankas. Akses hanya lewat `ContentResolver`.
- Kolom query: `_id, name, rel_path, size, modified, added_at, source, package, mime, uri, tags, collection, favorite, type, thumb_uri`.
  Parameter: `type` (image|video|audio|doc|other), `source`, `q`, `tag`, `collection`, `month` (yyyy-MM), `favorite=1`,
  `favorites_first=1`, `sort` (name|size|added|modified|source|type, akhiran `_desc`), `limit` dan `offset` (paginasi).
  Jumlah total hasil ada di `cursor.extras.getInt("total")`. Nilai filter: `call("facets")`.
- Pakai `VaultClient.page(VaultQuery)`, `facets()`, dan `thumbnailCached(file)`; jangan memuat seluruh Brankas sekaligus.
- Baca/tulis lewat kolom `uri`: `openInputStream`, `openOutputStream(uri, "wt")`, `openFileDescriptor(uri, "rw")`.
  Tambah: `insert` (ContentValues `name`, opsional `source`). Ubah: `update` (`name`, `tags`, `collection`, `favorite`).
  Hapus: `delete`.
- Sampah, Klip, dan Catatan tidak terlihat oleh API. Itu disengaja.

## Aturan kerja

- Gunakan kelas `VaultClient.kt` (dari folder `client-kit` Overlay Calc) apabila sudah ada; jangan menulis ulang.
- Semua query dan I/O file di thread background (coroutine `Dispatchers.IO` atau executor).
- Tangani: provider tidak ada (Overlay Calc belum terpasang), `SecurityException` (tanda tangan beda),
  hasil kosong. Tampilkan pesan yang jelas.
- Gunakan `loadThumbnail` atau `inSampleSize`, jangan decode gambar penuh untuk daftar.
- Jangan menyimpan salinan file Brankas secara permanen kecuali diminta; baca langsung lewat URI.
- Dokumentasi lengkap: `docs/VAULT_API.md` dan `client-kit/KEYSTORE.md` di repo Overlay Calc.
- Kode harus dapat dikompilasi tanpa uji lokal (build dilakukan di GitHub Actions). Pakai API konservatif.
