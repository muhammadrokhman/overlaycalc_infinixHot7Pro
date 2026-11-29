# Prompt: fitur "Buka dari Brankas" untuk aplikasi klien

Tempel prompt di bawah ini ke Claude (atau asisten lain) di proyek aplikasi klien milikmu.
Ganti `{namaRelevan}` dengan nama fitur di aplikasi tujuan, misalnya "gambar" atau "dokumen".
Lihat juga [VAULT_API.md](VAULT_API.md) untuk detail API.

````text
Tambahkan fitur "Buka {namaRelevan}" pada aplikasi ini. Fitur ini membuka dialog berisi file-file
dari aplikasi "Overlay Calc" (brankas) milik saya, lalu mengembalikan file yang dipilih ke alur aplikasi.
Aplikasi ini bersifat umum, jadi buat sebagai modul yang bisa dipakai ulang.

KONTEKS API (ContentProvider milik Overlay Calc)
- Authority: com.emrobinso.overlaycalc.vault
- Permission (signature, hanya aplikasi dengan keystore yang sama):
  com.emrobinso.overlaycalc.permission.ACCESS_VAULT
- Daftar:  content://com.emrobinso.overlaycalc.vault/files
  Parameter query opsional: type (image|video|audio|doc|other), source, q (cari nama),
  tag, collection, favorite=1, sort (name|size|added|modified|source, tambah akhiran _desc), limit.
- Kolom: _id, name, rel_path, size, modified, added_at, source, package, mime, uri,
  tags (dipisah koma), collection, favorite (0/1).
- Baca/tulis lewat ContentResolver pada kolom "uri": openInputStream, openOutputStream(uri,"wt"),
  openFileDescriptor(uri,"rw"). Ubah nama/atribut: update dengan ContentValues
  ("name", "tags", "collection", "favorite"). Hapus: delete.
- Tambah file baru: insert ke URI daftar dengan ContentValues("name", opsional "source").
- Tidak butuh izin storage. Info ringkas: contentResolver.call(base, "info", null, null).

YANG HARUS DIBUAT
1. Manifest di aplikasi ini:
   <uses-permission android:name="com.emrobinso.overlaycalc.permission.ACCESS_VAULT" />
   <queries><provider android:authorities="com.emrobinso.overlaycalc.vault" /></queries>
   Pastikan aplikasi ini ditandatangani keystore yang sama dengan Overlay Calc
   (debug.keystore bersama, alias androiddebugkey, sandi android).

2. Satu kelas reusable VaultPicker, misalnya:
   VaultPicker.show(context, VaultPicker.Options(
       title = "Buka {namaRelevan}",          // judul menyesuaikan fitur
       types = setOf("image"),                 // filter awal, kosong = semua
       multiple = true,                        // pilih satu atau banyak
       onResult = { list: List<VaultFile> -> ... }
   ))
   data class VaultFile(val uri: Uri, val name: String, val mime: String, val size: Long,
                        val source: String, val addedAt: Long,
                        val tags: List<String>, val collection: String, val favorite: Boolean)

3. Dialog (Compose atau View, ikuti gaya aplikasi ini):
   - Daftar/grid (ganti dengan tombol: daftar, grid 3, grid 5) dengan thumbnail untuk gambar dan video
     (muat di background, cache LRU, sampling). Pada grid 5 tampilkan nama maksimal 6 karakter.
   - Kotak cari, filter tipe, filter sumber (aplikasi pengirim), filter tag, filter koleksi,
     tombol "Favorit saja", urutan (terbaru, nama, ukuran). File favorit tampil paling atas.
   - Pilih ganda dengan tombol "Buka (N)" jika multiple = true.
   - Tampilkan nama, ukuran, tanggal, sumber, tag, dan koleksi di tiap baris.
   - Segarkan otomatis lewat ContentObserver pada URI daftar.

4. Cara file dipakai (sesuaikan dengan alur aplikasi ini, tanyakan jika ragu):
   - Default: kembalikan URI content:// dan baca langsung lewat ContentResolver.
   - Jika bagian lain aplikasi butuh File biasa: sediakan helper copyToCache(uri): File.
   - Untuk mengedit dan menyimpan balik: tulis lewat openOutputStream(uri, "wt"),
     atau "Simpan sebagai baru" lewat insert().
   - Opsional: setelah menyimpan, tandai file dengan tag (mis. "diedit") lewat update().

5. Penanganan kesalahan, tampilkan pesan yang jelas:
   - Overlay Calc belum terpasang atau provider tidak ditemukan.
   - SecurityException (tanda tangan tidak sama): jelaskan agar memakai keystore yang sama.
   - Brankas kosong atau tidak ada hasil untuk filter.
   - Jalankan query dan baca file di thread background, jangan di main thread.

6. Pasang tombol/menu "Buka dari Brankas" pada layar yang relevan di aplikasi ini
   dan sambungkan hasilnya ke alur yang ada (mis. impor gambar ke editor, buka dokumen).

BATASAN
- Jangan menambah dependensi berat. Cukup AndroidX dan Kotlin standar.
- Kode harus kompilasi tanpa uji lokal. Gunakan API konservatif.
- Jangan menulis ke luar brankas atau meminta izin storage.

Setelah selesai, jelaskan ringkas bagian mana yang saya perlu sesuaikan
(nama fitur {namaRelevan}, tipe file, dan titik penyambungan hasil).
````
