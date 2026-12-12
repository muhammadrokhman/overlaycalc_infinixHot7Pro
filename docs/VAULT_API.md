# API Brankas (VaultProvider)

> Paket siap pakai untuk aplikasi klien (kelas `VaultClient.kt`, panduan keystore, `CLAUDE.md`) ada di folder `client-kit/`.

Aplikasi Overlay Calc menyediakan ContentProvider untuk aplikasi lain **yang ditandatangani dengan keystore yang sama**
(permission `signature`). Aplikasi lain tanpa tanda tangan yang sama ditolak sistem Android.

- Authority: `com.emrobinso.overlaycalc.vault`
- Permission: `com.emrobinso.overlaycalc.permission.ACCESS_VAULT`

## Di aplikasi klien

`AndroidManifest.xml`:

```xml
<uses-permission android:name="com.emrobinso.overlaycalc.permission.ACCESS_VAULT" />
<queries>
    <provider android:authorities="com.emrobinso.overlaycalc.vault" />
</queries>
```

Aplikasi klien harus dibangun dengan `app/debug.keystore` yang sama (alias `androiddebugkey`, sandi `android`)
atau keystore rilis yang sama dengan aplikasi ini. Pasang Overlay Calc terlebih dahulu.

## Daftar file

```kotlin
val base = Uri.parse("content://com.emrobinso.overlaycalc.vault/files")
val uri = base.buildUpon()
    .appendQueryParameter("type", "image")       // image | video | audio | doc | other
    .appendQueryParameter("source", "WhatsApp")  // opsional
    .appendQueryParameter("q", "foto")           // opsional, cari nama
    .appendQueryParameter("tag", "kerja")        // opsional, filter tag
    .appendQueryParameter("collection", "Proyek A") // opsional, filter koleksi
    .appendQueryParameter("favorite", "1")       // opsional, hanya yang disematkan
    .appendQueryParameter("month", "2026-12")    // opsional, bulan ditambahkan (yyyy-MM), untuk folder Bulan
    .appendQueryParameter("sort", "added_desc")  // name|size|added|modified|source|type (+ _desc)
    .appendQueryParameter("favorites_first", "1") // opsional, favorit di atas
    .appendQueryParameter("limit", "50")         // ukuran halaman
    .appendQueryParameter("offset", "100")       // paginasi: lewati 100 hasil pertama
    .build()
contentResolver.query(uri, null, null, null, null)?.use { c ->
    while (c.moveToNext()) {
        val name = c.getString(c.getColumnIndexOrThrow("name"))
        val fileUri = Uri.parse(c.getString(c.getColumnIndexOrThrow("uri")))
    }
}
```

Kolom: `_id, name, rel_path, size, modified, added_at, source, package, mime, uri, tags, collection, favorite, type, thumb_uri`
(`tags` dipisah koma, `favorite` 0 atau 1, `type` = image|video|audio|doc|other, `thumb_uri` kosong bila tipe tidak punya thumbnail).
File yang ada di Sampah tidak terlihat oleh API.

### Paginasi

Gunakan `limit` (ukuran halaman) dan `offset`. Jumlah seluruh hasil sesudah filter ada di extras cursor:

```kotlin
val total = cursor.extras.getInt("total")       // juga "offset" dan "limit"
val pageCount = (total + pageSize - 1) / pageSize
```

### Folder virtual dan filter (facets)

`call("facets")` mengembalikan nilai filter beserta jumlahnya, untuk membuat chip filter atau tampilan folder
(Sumber, Bulan, Koleksi) seperti di Brankas:

```kotlin
val f = contentResolver.call(base, "facets", null, null)!!
f.getStringArray("source_names");     f.getIntArray("source_counts")
// juga: collection_*, tag_*, type_*, month_* (kunci "yyyy-MM", terbaru dulu), favorite_count, count
```

Untuk membuka sebuah folder, kirim query dengan `source=…`, `month=…`, atau `collection=…`.

### Thumbnail

Brankas membuat thumbnail JPEG (gambar, video, sampul audio) dan menyimpannya di disk privat aplikasi.
Thumbnail dihapus otomatis saat file dihapus, dipindah ke Sampah, diganti nama, atau ditulis ulang.

```kotlin
// 1. lewat kolom thumb_uri (semua versi Android); ?size=128|256|512
contentResolver.openInputStream(Uri.parse(thumbUri))?.use { BitmapFactory.decodeStream(it) }
// 2. lewat API standar Android 10+
contentResolver.loadThumbnail(fileUri, Size(256, 256), null)
```

Ukuran dibulatkan ke 128, 256, atau 512 piksel (sisi terpanjang). Tanpa thumbnail (dokumen, file rusak),
URI thumbnail melempar `FileNotFoundException`.

## Baca dan edit

```kotlin
contentResolver.openInputStream(fileUri)          // baca
contentResolver.openOutputStream(fileUri, "wt")   // timpa isi (mode "w", "wt", "wa", "rw" juga bisa)
contentResolver.openFileDescriptor(fileUri, "rw") // akses acak untuk editor besar
```

Perubahan dikirim lewat `notifyChange` saat file ditutup.

## Tambah, ganti nama, hapus

```kotlin
val v = ContentValues().apply {
    put("name", "hasil-edit.png")
    put("source", "Editor Saya")   // opsional; default: nama aplikasi pemanggil
}
val newUri = contentResolver.insert(base, v)      // membuat file kosong, lalu tulis lewat openOutputStream
contentResolver.update(fileUri, ContentValues().apply { put("name", "baru.png") }, null, null)
// atur atribut (semua opsional): tags, collection, favorite
contentResolver.update(fileUri, ContentValues().apply {
    put("tags", "kerja logo")
    put("collection", "Proyek A")
    put("favorite", 1)
}, null, null)
contentResolver.delete(fileUri, null, null)
```

## Info

```kotlin
val b = contentResolver.call(base, "info", null, null)  // count, total_size, version (2), features
```
