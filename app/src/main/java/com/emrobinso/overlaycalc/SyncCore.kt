package com.emrobinso.overlaycalc

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Kesalahan tingkat aplikasi dari HP sumber (bukan putus sambungan). */
class SyncError(msg: String) : Exception(msg)

/** Identitas perangkat untuk fitur Sinkron. */
object SyncId {
    fun id(ctx: Context): String {
        val sp = Prefs.sp(ctx)
        val cur = sp.getString("sync_id", null)
        if (!cur.isNullOrEmpty()) return cur
        val n = UUID.randomUUID().toString()
        sp.edit().putString("sync_id", n).apply()
        return n
    }

    fun sid8(ctx: Context): String = id(ctx).replace("-", "").take(8)

    fun name(ctx: Context): String {
        val m = (Build.MODEL ?: "Android").replace(Regex("[^A-Za-z0-9 ._-]"), "").trim()
        return if (m.isEmpty()) "Android" else m.take(30)
    }

    fun clean(s: String, max: Int): String {
        val sb = StringBuilder()
        for (ch in s) sb.append(if (ch < ' ') ' ' else ch)
        return sb.toString().trim().take(max)
    }

    fun sha256Hex(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder()
        for (b in d) sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xff))
        return sb.toString()
    }
}

/**
 * Kanal terenkripsi antar dua HP yang menjalankan aplikasi ini.
 * Pertukaran kunci ECDH (secp256r1) sementara per sambungan, enkripsi AES-256-GCM per bingkai
 * dengan nonce berurutan. Kode 4 digit diturunkan dari kunci sesi dan ditampilkan di kedua layar,
 * supaya pengguna bisa mencocokkan (tanpa mengetik apa pun).
 */
class SecureChannel private constructor(
    private val din: DataInputStream,
    private val dout: DataOutputStream,
    private val key: SecretKeySpec,
    private val sendDir: Int,
    val code: String,
    /** Nilai turunan kunci sesi, untuk mengikat bukti identitas ke sambungan ini. */
    val binding: String
) {
    /** Batas ukuran bingkai yang diterima. Klien menaikkannya untuk menerima daftar besar. */
    var maxFrame: Int = 64 * 1024

    private var sendCtr = 0L
    private var recvCtr = 0L
    private val encCipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val decCipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")

    private fun nonce(dir: Int, ctr: Long): ByteArray {
        val n = ByteArray(12)
        n[0] = dir.toByte()
        for (i in 0 until 8) n[4 + i] = (ctr shr (56 - 8 * i)).toByte()
        return n
    }

    fun sendBytes(buf: ByteArray, len: Int = buf.size) {
        encCipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(sendDir, sendCtr++)))
        val ct = encCipher.doFinal(buf, 0, len)
        dout.writeInt(ct.size)
        dout.write(ct)
        dout.flush()
    }

    fun recvBytes(): ByteArray {
        val n = din.readInt()
        if (n < 16 || n > maxFrame + 16) throw IOException("Bingkai tidak valid")
        val ct = ByteArray(n)
        din.readFully(ct)
        try {
            decCipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(1 - sendDir, recvCtr++)))
            return decCipher.doFinal(ct)
        } catch (e: GeneralSecurityException) {
            throw IOException("Dekripsi gagal")
        }
    }

    fun sendJson(o: JSONObject) {
        sendBytes(o.toString().toByteArray(Charsets.UTF_8))
    }

    fun recvJson(): JSONObject {
        try {
            return JSONObject(String(recvBytes(), Charsets.UTF_8))
        } catch (e: org.json.JSONException) {
            throw IOException("Data tidak valid")
        }
    }

    companion object {
        private const val MAGIC = 0x4F435331

        fun open(socket: Socket, isServer: Boolean): SecureChannel {
            val din = DataInputStream(BufferedInputStream(socket.getInputStream(), 65536))
            val dout = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 65536))
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"))
            val kp = kpg.generateKeyPair()
            val mine = kp.public.encoded
            dout.writeInt(MAGIC)
            dout.writeShort(mine.size)
            dout.write(mine)
            dout.flush()
            if (din.readInt() != MAGIC) throw IOException("Bukan perangkat Sinkron")
            val len = din.readUnsignedShort()
            if (len < 40 || len > 200) throw IOException("Kunci tidak valid")
            val theirs = ByteArray(len)
            din.readFully(theirs)
            val secret: ByteArray
            try {
                val peer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs))
                val ka = KeyAgreement.getInstance("ECDH")
                ka.init(kp.private)
                ka.doPhase(peer, true)
                secret = ka.generateSecret()
            } catch (e: GeneralSecurityException) {
                throw IOException("Pertukaran kunci gagal")
            }
            val clientPub = if (isServer) theirs else mine
            val serverPub = if (isServer) mine else theirs
            val md = MessageDigest.getInstance("SHA-256")
            md.update("OCS1".toByteArray())
            md.update(secret)
            md.update(clientPub)
            md.update(serverPub)
            val k = md.digest()
            val cd = MessageDigest.getInstance("SHA-256").digest(k + "code".toByteArray())
            val num = (((cd[0].toInt() and 0xff) shl 8) or (cd[1].toInt() and 0xff)) % 10000
            val code = String.format(Locale.US, "%04d", num)
            val bind = MessageDigest.getInstance("SHA-256").digest(k + "bind".toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return SecureChannel(din, dout, SecretKeySpec(k, "AES"), if (isServer) 1 else 0, code, bind)
        }
    }
}
