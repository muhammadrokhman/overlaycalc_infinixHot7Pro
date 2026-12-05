package com.emrobinso.overlaycalc

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast

/**
 * Impor catatan dari file (penjelajah file sistem) atau URL https.
 * Extras: "dir" (klip/catatan), "label" (nama papan untuk tampilan).
 */
class NotesImportActivity : Activity() {
    private var dir = "klip"
    private var label = "Klip"
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dir = intent?.getStringExtra("dir") ?: "klip"
        label = intent?.getStringExtra("label") ?: "Klip"
        if (dir != "klip" && dir != "catatan") {
            finish()
            return
        }
        if (savedInstanceState == null) chooseSource()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun show(b: AlertDialog.Builder) {
        dialog?.dismiss()
        val d = b.create()
        d.setOnCancelListener { finish() }
        d.show()
        dialog = d
    }

    private fun chooseSource() {
        show(
            AlertDialog.Builder(this)
                .setTitle("Impor ke $label")
                .setItems(arrayOf("Dari file…", "Dari URL…")) { _, which ->
                    if (which == 0) pickFile() else askUrl()
                }
                .setNegativeButton("Batal") { _, _ -> finish() }
        )
    }

    private fun pickFile() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            startActivityForResult(i, 77)
        } catch (e: Exception) {
            toast("Penjelajah file tidak tersedia")
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 77) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            finish()
            return
        }
        Thread {
            val text: String? = try {
                contentResolver.openInputStream(uri)?.use { NotesTransfer.readLimited(it) }
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (text == null) {
                    toast("Gagal membaca file, atau lebih dari 10 MB")
                    finish()
                } else {
                    handleText(text)
                }
            }
        }.start()
    }

    private fun askUrl() {
        val et = EditText(this)
        et.hint = "https://…"
        et.inputType = InputType.TYPE_TEXT_VARIATION_URI
        et.setSingleLine(true)
        show(
            AlertDialog.Builder(this)
                .setTitle("URL file JSON")
                .setView(et)
                .setPositiveButton("Unduh") { _, _ -> fetch(et.text.toString()) }
                .setNegativeButton("Batal") { _, _ -> finish() }
        )
    }

    private fun fetch(url: String) {
        if (url.isBlank()) {
            finish()
            return
        }
        toast("Mengunduh…")
        Thread {
            var text: String? = null
            var err = ""
            try {
                text = NotesTransfer.fetchUrl(url)
            } catch (e: Exception) {
                err = e.message ?: "Gagal mengunduh"
            }
            runOnUiThread {
                if (text == null) {
                    toast(err)
                    finish()
                } else {
                    handleText(text)
                }
            }
        }.start()
    }

    private fun handleText(text: String) {
        val parsed = NotesTransfer.parse(text)
        val notes = parsed.notes
        if (notes == null) {
            toast(parsed.error ?: "File tidak valid")
            finish()
            return
        }
        val pv = NotesTransfer.preview(this, dir, notes)
        val sb = StringBuilder()
        sb.append("${pv.total} catatan di file, ${pv.duplicates} sudah ada, ${pv.newTags} tag baru.")
        if (parsed.board.isNotEmpty() && parsed.board != dir) {
            sb.append("\n\n⚠ File ini berasal dari papan \"${parsed.board}\", tujuan impor: \"$dir\".")
        }
        sb.append("\n\nDuplikat = teks identik.")
        show(
            AlertDialog.Builder(this)
                .setTitle("Impor ke $label")
                .setMessage(sb.toString())
                .setPositiveButton("Lewati duplikat") { _, _ -> run(notes, false) }
                .setNeutralButton("Gabung tag") { _, _ -> run(notes, true) }
                .setNegativeButton("Batal") { _, _ -> finish() }
        )
    }

    private fun run(notes: List<NotesTransfer.Note>, merge: Boolean) {
        Thread {
            var msg: String
            try {
                val r = NotesTransfer.apply(this, dir, notes, merge)
                msg = "${r.first} catatan ditambahkan" + if (merge) ", ${r.second} tag digabung" else ""
            } catch (e: Exception) {
                msg = "Impor gagal"
            }
            runOnUiThread {
                toast(msg)
                finish()
            }
        }.start()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
