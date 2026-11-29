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
