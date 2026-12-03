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
    .appendQueryParameter("sort", "added_desc")  // name|size|added|modified|source (+ _desc)
    .appendQueryParameter("limit", "50")
    .build()
contentResolver.query(uri, null, null, null, null)?.use { c ->
    while (c.moveToNext()) {
        val name = c.getString(c.getColumnIndexOrThrow("name"))
        val fileUri = Uri.parse(c.getString(c.getColumnIndexOrThrow("uri")))
    }
}
```

Kolom: `_id, name, rel_path, size, modified, added_at, source, package, mime, uri, tags, collection, favorite`
(`tags` dipisah koma, `favorite` 0 atau 1). File yang ada di Sampah tidak terlihat oleh API.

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
val b = contentResolver.call(base, "info", null, null)  // count, total_size, version
```
