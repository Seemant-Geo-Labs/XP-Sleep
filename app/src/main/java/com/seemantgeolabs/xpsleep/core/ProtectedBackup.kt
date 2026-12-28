package com.seemantgeolabs.xpsleep.core

import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** One self-contained file per export. Version 1 wraps a complete ZIP in a Tink stream. */
object ProtectedBackup {
    const val MIN_CHARS = 12
    const val MAX_CHARS = 256
    private val prefix = "XP-SLEEP/1\n".toByteArray()
    private const val SALT_SIZE = 16

    fun matches(input: BufferedInputStream): Boolean {
        input.mark(prefix.size)
        return try { prefix.all { input.read() == it.toInt() } } finally { input.reset() }
    }

    private fun stream(passphrase: CharArray, salt: ByteArray): StreamingAead {
        val spec = PBEKeySpec(passphrase, salt, 600_000, 256)
        val bytes = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally { spec.clearPassword() }
        return try {
            AesGcmHkdfStreaming(bytes, "HmacSha256", 32, 1 shl 20, 0)
        } finally { bytes.fill(0) }
    }

    fun write(output: OutputStream, passphrase: CharArray, backup: (OutputStream) -> Unit) {
        require(passphrase.size in MIN_CHARS..MAX_CHARS && passphrase.any { !it.isWhitespace() })
        val salt = ByteArray(SALT_SIZE).also(SecureRandom()::nextBytes)
        val header = prefix + salt
        val cipher = stream(passphrase, salt)
        output.write(header)
        cipher.newEncryptingStream(output, header).use(backup)
    }

    fun prepare(input: InputStream, cache: File, passphrase: CharArray): ImportBatch {
        require(passphrase.size in 1..MAX_CHARS)
        try {
            val data = DataInputStream(input)
            val version = ByteArray(prefix.size).also(data::readFully)
            require(version.contentEquals(prefix)) { "Choose an encrypted XP-Sleep backup." }
            val salt = ByteArray(SALT_SIZE).also(data::readFully)
            val decrypted = stream(passphrase, salt).newDecryptingStream(data, version + salt)
            // Archive.prepare reads the entire ZIP before it offers any records for import.
            return decrypted.use { Archive.prepare(it, cache, requireZip = true) }
        } catch (failure: IOException) {
            throw IllegalArgumentException("Couldn’t open the backup. Check the passphrase, file and free space.", failure)
        }
    }
}
