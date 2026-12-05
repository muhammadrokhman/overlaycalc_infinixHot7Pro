package com.emrobinso.overlaycalc

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * Target share: muncul di menu Bagikan aplikasi apa pun. File disimpan ke Brankas
 * di folder Dibagikan/<nama aplikasi pengirim>/, teks disimpan sebagai .txt.
 */
class ShareReceiverActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        if (i == null) {
            finish()
            return
        }
        val src = resolveSource()
        val pkg = src.first
        val label = src.second
        val uris = collectUris(i)
        val text: String? = if (uris.isEmpty()) i.getStringExtra(Intent.EXTRA_TEXT) else null
        if (uris.isEmpty() && text.isNullOrBlank()) {
            Toast.makeText(this, "Tidak ada yang bisa disimpan", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val maybePin = text != null && PinterestFetcher.findUrl(text) != null
        Toast.makeText(this, if (maybePin) "Mengambil gambar pin…" else "Menyimpan ke Brankas…", Toast.LENGTH_SHORT).show()
        Thread {
            var ok = 0
            var fail = 0
            val dir = Vault.sourceDir(this, label)
            val now = System.currentTimeMillis()
            for (u in uris) {
                try {
                    val target = FileOps.uniqueTarget(dir, displayName(u))
                    val input = contentResolver.openInputStream(u)
                    if (input == null) {
                        fail++
                    } else {
                        input.use { ins ->
                            FileOutputStream(target).use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = ins.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        Vault.record(this, Vault.relOf(this, target), label, pkg, now)
                        ok++
                    }
                } catch (e: Exception) {
                    fail++
                }
            }
            var pinMsg = ""
            if (text != null && text.isNotBlank()) {
                val pinUrl = PinterestFetcher.findUrl(text)
                var done = false
                if (pinUrl != null) {
                    try {
                        val pdir = Vault.sourceDir(this, "Pinterest")
                        val r = PinterestFetcher.fetch(pinUrl, pdir)
                        if (r != null) {
                            val rel = Vault.relOf(this, r.file)
                            Vault.record(this, rel, "Pinterest", "com.pinterest", now)
                            VaultMeta.update(this, listOf(rel)) { a ->
                                Attr2.addTag(a, "pinterest")
                            }
                            ok++
                            done = true
                            pinMsg = "Gambar pin Pinterest tersimpan"
                        } else {
                            pinMsg = "Gambar pin tidak bisa diambil, tautan disimpan sebagai teks"
                        }
                    } catch (e: Exception) {
                        pinMsg = "Gambar pin tidak bisa diambil, tautan disimpan sebagai teks"
                    }
                }
                if (!done) {
                    try {
                        val first = text.trim().lines().first().trim()
                        val base = Vault.sanitize(if (first.length > 40) first.substring(0, 40) else first)
                        val target = FileOps.uniqueTarget(dir, "$base.txt")
                        target.writeText(text)
                        Vault.record(this, Vault.relOf(this, target), label, pkg, now)
                        ok++
                    } catch (e: Exception) {
                        fail++
                    }
                }
            }
            runOnUiThread {
                val msg = if (fail == 0) {
                    if (pinMsg.isNotEmpty()) pinMsg else "$ok item disimpan ke Brankas · dari $label"
                } else {
                    "$ok tersimpan, $fail gagal"
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                finish()
            }
        }.start()
    }

    /** Aplikasi pengirim, dari referrer (android-app://<paket>). */
    private fun resolveSource(): Pair<String, String> {
        var pkg = ""
        try {
            val r = referrer
            if (r != null && r.scheme == "android-app") pkg = r.host ?: ""
        } catch (e: Exception) {
        }
        if (isUnknownPkg(pkg)) {
            try {
                val extra = intent.getStringExtra("android.intent.extra.REFERRER_NAME")
                if (extra != null) {
                    val u = Uri.parse(extra)
                    if (u.scheme == "android-app") pkg = u.host ?: ""
                }
            } catch (e: Exception) {
            }
        }
        if (isUnknownPkg(pkg)) return Pair("", "Tidak diketahui")
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) {
            pkg
        }
        return Pair(pkg, label)
    }

    private fun isUnknownPkg(pkg: String): Boolean =
        pkg.isEmpty() || pkg == packageName || pkg == "android"

    private fun collectUris(i: Intent): List<Uri> {
        val out = ArrayList<Uri>()
        try {
            if (i.action == Intent.ACTION_SEND_MULTIPLE) {
                if (Build.VERSION.SDK_INT >= 33) {
                    val many = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    if (many != null) out.addAll(many)
                } else {
                    @Suppress("DEPRECATION")
                    val many = i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                    if (many != null) out.addAll(many)
                }
            } else if (i.action == Intent.ACTION_SEND) {
                if (Build.VERSION.SDK_INT >= 33) {
                    val one = i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    if (one != null) out.add(one)
                } else {
                    @Suppress("DEPRECATION")
                    val one = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                    if (one != null) out.add(one)
                }
            }
        } catch (e: Exception) {
        }
        if (out.isEmpty()) {
            val cd = i.clipData
            if (cd != null) {
                for (k in 0 until cd.itemCount) {
                    val u = cd.getItemAt(k).uri
                    if (u != null) out.add(u)
                }
            }
        }
        return out
    }

    private fun displayName(uri: Uri): String {
        var name = ""
        try {
            val c = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (c != null) {
                try {
                    if (c.moveToFirst()) name = c.getString(0) ?: ""
                } finally {
                    c.close()
                }
            }
        } catch (e: Exception) {
        }
        if (name.isBlank()) name = uri.lastPathSegment ?: ""
        if (name.isBlank()) name = "berkas"
        if (!name.contains('.')) {
            val mime = try {
                contentResolver.getType(uri)
            } catch (e: Exception) {
                null
            }
            val ext = if (mime != null) MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) else null
            if (ext != null) name = "$name.$ext"
        }
        return Vault.sanitize(File(name).name)
    }
}

/** Helper kecil untuk menambah tag tanpa menimpa atribut lain. */
object Attr2 {
    fun addTag(a: VaultMeta.Attr, tag: String): VaultMeta.Attr =
        if (a.tags.contains(tag)) a else VaultMeta.Attr(a.tags + tag, a.coll, a.fav)
}
