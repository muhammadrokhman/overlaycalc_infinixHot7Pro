package com.emrobinso.overlaycalc

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.File

/**
 * Impor / ekspor mindmap (.mm) dan diagram (.txt) lewat penjelajah file sistem.
 * Extras: "export" = nama yang diekspor (tanpa extra berarti impor); "diagram" = true untuk tab Diagram.
 */
class MindmapTransferActivity : Activity() {

    companion object {
        const val ACTION_CHANGED = "com.emrobinso.overlaycalc.MINDMAP_CHANGED"
        private const val REQ_IMPORT = 81
        private const val REQ_EXPORT = 82
    }

    private val diagram: Boolean get() = intent?.getBooleanExtra("diagram", false) == true
    private val store by lazy {
        if (diagram) MindStore(File(filesDir, "diagram"), ".txt", "Diagram") else MindStore(File(filesDir, "mindmap"))
    }
    private val exportName: String? get() = intent?.getStringExtra("export")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        try {
            val name = exportName
            val i = Intent(if (name == null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            // octet-stream supaya akhiran .mm tidak diganti penjelajah file
            i.type = if (name == null) "*/*" else "application/octet-stream"
            if (name != null) i.putExtra(Intent.EXTRA_TITLE, name + if (diagram) ".txt" else ".mm")
            startActivityForResult(i, if (name == null) REQ_IMPORT else REQ_EXPORT)
        } catch (e: Exception) {
            done("Penjelajah file tidak tersedia")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            done(null)
            return
        }
        Thread {
            var imported: String? = null
            val msg = try {
                if (requestCode == REQ_EXPORT) {
                    val content = store.read(exportName!!)
                    contentResolver.openOutputStream(uri, "wt")!!.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                    if (diagram) "Diagram diekspor" else "Mindmap diekspor"
                } else {
                    val text = contentResolver.openInputStream(uri)?.use { NotesTransfer.readLimited(it) }
                    requireNotNull(text) { "File tidak terbaca atau lebih dari 10 MB" }
                    imported = if (diagram) {
                        val parsed = Diagrams.parse(text)
                        val file = displayName(uri)?.replace(Regex("\\.(txt|json|ya?ml|mmd|mermaid)$", RegexOption.IGNORE_CASE), "")
                        store.create(file ?: parsed.kind, text)
                    } else {
                        val map = MindMap.parse(text)
                        val wanted = displayName(uri)?.removeSuffix(".mm")?.removeSuffix(".MM") ?: map.text(map.root)
                        store.create(wanted, map.toXml())
                    }
                    "Diimpor: $imported"
                }
            } catch (e: IllegalArgumentException) {
                e.message ?: "File tidak valid"
            } catch (e: Exception) {
                if (requestCode == REQ_EXPORT) "Ekspor gagal" else "Impor gagal"
            }
            runOnUiThread {
                if (imported != null) sendBroadcast(Intent(ACTION_CHANGED).setPackage(packageName))
                done(msg)
            }
        }.start()
    }

    private fun displayName(uri: android.net.Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    private fun done(msg: String?) {
        if (msg != null) Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
        // tampilkan lagi jendela melayang yang tadi diperkecil
        if (OverlayService.running) {
            try {
                startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_SHOW))
            } catch (e: Exception) {
            }
        }
        finish()
    }
}
