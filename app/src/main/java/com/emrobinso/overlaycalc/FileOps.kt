package com.emrobinso.overlaycalc

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class Cancelled : Exception("Dibatalkan")

class Stats(var bytes: Long = 0L, var files: Int = 0, var dirs: Int = 0)

object FileOps {

    fun hasStorageAccess(ctx: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
                ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun mimeOf(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"

    fun openExternal(ctx: Context, f: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(uri, mimeOf(f))
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Bagikan file ke aplikasi lain lewat menu share sistem. */
    fun shareFiles(ctx: Context, files: List<File>): Boolean {
        if (files.isEmpty()) return false
        return try {
            val uris = files.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", it) }
            val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
            if (uris.size == 1) {
                send.type = mimeOf(files[0])
                send.putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                send.type = "*/*"
                send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            val clip = ClipData.newRawUri("", uris[0])
            for (k in 1 until uris.size) clip.addItem(ClipData.Item(uris[k]))
            send.clipData = clip
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val chooser = Intent.createChooser(send, "Bagikan")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(chooser)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun formatSize(b: Long): String {
        if (b < 1024) return "$b B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = b.toDouble()
        var i = -1
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        val fmt = if (v >= 100) "%.0f %s" else "%.1f %s"
        return String.format(Locale.US, fmt, v, units[i])
    }

    fun isSymlink(f: File): Boolean = try {
        Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        false
    }

    fun isInside(child: File, parent: File): Boolean {
        val c = child.canonicalPath
        val p = parent.canonicalPath
        return c == p || c.startsWith(p + File.separator)
    }

    fun uniqueTarget(dir: File, name: String): File {
        val first = File(dir, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        var f: File
        do {
            f = File(dir, "$base ($n)$ext")
            n++
        } while (f.exists())
        return f
    }

    /** Salin file/folder ke dstDir. Nama bentrok otomatis diberi akhiran (1), (2), dst. */
    fun copyTree(src: File, dstDir: File, cancel: AtomicBoolean, onFile: (String) -> Unit): File {
        if (cancel.get()) throw Cancelled()
        if (src.isDirectory) {
            if (isInside(dstDir, src)) {
                throw IllegalStateException("Folder tidak bisa disalin ke dalam dirinya sendiri")
            }
            val dst = uniqueTarget(dstDir, src.name)
            if (!dst.mkdirs()) throw IllegalStateException("Gagal membuat folder ${dst.name}")
            val kids = src.listFiles()
            if (kids != null) {
                for (k in kids) {
                    if (!isSymlink(k)) copyTree(k, dst, cancel, onFile)
                }
            }
            dst.setLastModified(src.lastModified())
            return dst
        }
        val dst = uniqueTarget(dstDir, src.name)
        onFile(src.name)
        try {
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (cancel.get()) throw Cancelled()
                        out.write(buf, 0, n)
                    }
                }
            }
        } catch (e: Exception) {
            dst.delete()
            throw e
        }
        dst.setLastModified(src.lastModified())
        return dst
    }

    fun deleteTree(f: File): Boolean {
        var ok = true
        if (f.isDirectory && !isSymlink(f)) {
            val kids = f.listFiles()
            if (kids != null) {
                for (k in kids) {
                    if (!deleteTree(k)) ok = false
                }
            }
        }
        if (!f.delete()) ok = false
        return ok
    }

    fun moveTree(src: File, dstDir: File, cancel: AtomicBoolean, onFile: (String) -> Unit): File {
        val parent = src.parentFile
        if (parent != null && parent.canonicalPath == dstDir.canonicalPath) return src
        if (src.isDirectory && isInside(dstDir, src)) {
            throw IllegalStateException("Folder tidak bisa dipindah ke dalam dirinya sendiri")
        }
        val dst = uniqueTarget(dstDir, src.name)
        if (src.renameTo(dst)) return dst
        val copied = copyTree(src, dstDir, cancel, onFile)
        if (!deleteTree(src)) throw IllegalStateException("Sebagian sumber gagal dihapus setelah disalin")
        return copied
    }

    fun stats(files: List<File>): Stats {
        val s = Stats()
        for (f in files) walkStats(f, s)
        return s
    }

    private fun walkStats(f: File, s: Stats) {
        if (f.isDirectory && !isSymlink(f)) {
            s.dirs++
            val kids = f.listFiles()
            if (kids != null) {
                for (k in kids) walkStats(k, s)
            }
        } else {
            s.files++
            s.bytes += f.length()
        }
    }
}
