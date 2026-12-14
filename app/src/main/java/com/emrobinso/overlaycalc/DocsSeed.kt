package com.emrobinso.overlaycalc

import android.content.Context
import java.io.File

/** Mengisi catatan rahasia dengan dokumentasi bawaan (sekali saja, per versi dokumentasi). */
object DocsSeed {
    private const val VERSION = 1
    private const val KEY = "docs_seed_version"

    private val docs = listOf(
        Pair("VAULT_API.md", "📘 Dokumentasi API Brankas (VAULT_API)"),
        Pair("PROMPT_CLIENT_BUKA_DARI_BRANKAS.md", "📘 Prompt klien: Buka dari Brankas")
    )

    private const val PROMPT_KEY = "prompt_seed_done"

    private val prompt = """
hubungkan ke repository saya {namarepo}.
REPO_MAP.md berisi daftar class dan fungsi, bukan kode lengkap.

1. Satu chat untuk satu fitur atau satu bug.
2. Cari lokasinya di REPO_MAP.md. Buka file sesedikit mungkin (atau minta saya kirim), dengan alasan satu baris.
3. Kalau peta belum cukup, beri kata kunci untuk dicari di GitHub. Jangan menebak isi file.
4. Ubah hanya yang diminta. Jangan refactor atau ganti versi Gradle/library tanpa izin.
5. Kalau bisa push, langsung push tanpa menampilkan kode di chat. Kalau tidak, tulis hanya fungsi yang berubah, nama file, dan import baru. File baru ditulis utuh.
6. Kalau parameter fungsi berubah, periksa semua pemanggilnya (atau minta saya mencarinya).
7. Setelah push, beri link https://github.com/{username}/{repo}/releases/latest/download/{namaAppCamelCase}.apk tanpa mengecek build berulang. Kalau gagal, saya kirim baris error-nya.
8. Jawab singkat.

Akhiri setiap jawaban dengan satu blok json berisi: id_chat (buat sekali per chat, unik, jangan diubah), waktu (ISO 8601, +07:00), giliran (mulai dari 1), perkiraan_token_jawaban, perkiraan_token_chat (akumulatif), saran ("lanjut" jika di bawah 10000, "siapkan_chat_baru" jika 10000-20000, "chat_baru" jika di atas 20000). Angka token cukup taksiran, tanpa penjelasan tambahan.
""".trim()

    /** Satu catatan tersemat di Klip (mode biasa), dibuat sekali saja. */
    fun seedPrompt(ctx: Context) {
        val sp = Prefs.sp(ctx)
        if (sp.getBoolean(PROMPT_KEY, false)) return
        try {
            val now = System.currentTimeMillis()
            val n = NotesTransfer.Note("", prompt, emptyList(), true, now, now)
            NotesTransfer.apply(ctx, "klip", listOf(n), false)
            sp.edit().putBoolean(PROMPT_KEY, true).apply()
        } catch (e: Exception) {
        }
    }

    fun seed(ctx: Context) {
        val sp = Prefs.sp(ctx)
        if (sp.getInt(KEY, 0) >= VERSION) return
        val dir = File(ctx.filesDir, "catatan")
        dir.mkdirs()
        var id = System.currentTimeMillis()
        for (d in docs) {
            try {
                val text = ctx.assets.open(d.first).bufferedReader().use { it.readText() }
                var f = File(dir, "$id.txt")
                while (f.exists()) {
                    id++
                    f = File(dir, "$id.txt")
                }
                f.writeText(d.second + "\n\n" + text)
                id++
            } catch (e: Exception) {
            }
        }
        sp.edit().putInt(KEY, VERSION).apply()
    }
}
