package dev.h82.evenrealities.example

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** App-private encrypted key material; neither identity nor plaintext is used in file names. */
internal class SecureValueStore(private val directory: File, private val alias: String) {
    private fun file(identity: String): AtomicFile {
        require(identity.isNotBlank())
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it.toInt() and 255) }
        return AtomicFile(File(directory, "secure-$name.bin"))
    }
    @Synchronized private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }
    @Synchronized fun save(identity: String, value: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        cipher.updateAAD(identity.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value)
        val iv = cipher.iv; check(iv.size in 12..16)
        directory.mkdirs()
        val target = file(identity); val stream = target.startWrite()
        try { stream.write(byteArrayOf(1, iv.size.toByte())); stream.write(iv); stream.write(encrypted); target.finishWrite(stream) }
        catch (e: Exception) { target.failWrite(stream); throw e }
    }
    @Synchronized fun load(identity: String): ByteArray? {
        val target = file(identity)
        val bytes = try { target.openRead().use { it.readBytes() } } catch (_: java.io.FileNotFoundException) { return null }
        require(bytes.size >= 2 && bytes[0] == 1.toByte()) { "Stored key format is invalid" }
        val length = bytes[1].toInt() and 0xff
        require(length in 12..16 && bytes.size > 2 + length) { "Stored key format is invalid" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes.copyOfRange(2, 2 + length))) }
        cipher.updateAAD(identity.toByteArray(Charsets.UTF_8))
        val plain = cipher.doFinal(bytes.copyOfRange(2 + length, bytes.size))
        return plain
    }
}

internal class SecureGoMoreKeyStore(directory: File, alias: String = "dev.h82.evenrealities.gomore") {
    private val values = SecureValueStore(directory, alias)
    fun save(identity: String, key: String) {
        require(key.length == 64 && key.all { it.code < 128 }) { "Key must contain 64 ASCII characters" }
        values.save(identity, key.toByteArray(Charsets.US_ASCII))
    }
    fun load(identity: String): String? {
        val plain = values.load(identity) ?: return null
        require(plain.size == 64 && plain.all { (it.toInt() and 255) < 128 }) { "Stored key format is invalid" }
        return String(plain, Charsets.US_ASCII)
    }
}
