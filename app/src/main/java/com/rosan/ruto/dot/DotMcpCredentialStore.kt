package com.rosan.ruto.dot

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only ciphertext is stored; the per-install AES key stays in AndroidKeyStore. */
class DotMcpCredentialStore(
    context: Context,
    private val alias: String = "ruto.dot.mcp.credentials.v1"
) {
    private val file = AtomicFile(File(context.noBackupFilesDir, alias + ".bin"))
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val header = byteArrayOf(0x44, 0x4d, 0x43, 1) // DMC v1; authenticated.
    private val ivSize = 12
    private fun hasRecord() = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()
    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    @Synchronized
    fun load(): Pair<String, String>? {
        if (!hasRecord()) return null
        val record = file.openRead().use { input ->
            val buffer = ByteArray(1025)
            var used = 0
            while (used < buffer.size) {
                val n = input.read(buffer, used, buffer.size - used)
                if (n < 0) break
                used += n
            }
            require(used in (header.size + ivSize + 16)..1024)
            buffer.copyOf(used)
        }
        require(record.copyOfRange(0, header.size).contentEquals(header))
        val offset = header.size + ivSize
        val key = keyStore().getKey(alias, null) as? SecretKey ?: error("Missing credential key")
        val decrypted = cipher().apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, record.copyOfRange(header.size, offset)))
            updateAAD(header)
        }.doFinal(record, offset, record.size - offset)
        try {
            val fields = decrypted.decodeToString().split('\n', limit = 2)
            require(fields.size == 2 && DotMcpTunnel.validCredentials(fields[0], fields[1]))
            return fields[0] to fields[1]
        } finally {
            decrypted.fill(0)
        }
    }

    @Synchronized
    fun save(id: String, runtimeKey: String) {
        require(DotMcpTunnel.validCredentials(id, runtimeKey))
        val existingKey = keyStore().getKey(alias, null) as? SecretKey
        val key = existingKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
        val enc = cipher().apply { init(Cipher.ENCRYPT_MODE, key); updateAAD(header) }
        require(enc.iv.size == ivSize)
        val cleartext = (id + "\n" + runtimeKey).encodeToByteArray()
        val encrypted = try { enc.doFinal(cleartext) } finally { cleartext.fill(0) }
        val output = file.startWrite()
        try {
            output.write(header)
            output.write(enc.iv)
            output.write(encrypted)
            output.fd.sync()
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    @Synchronized
    fun forget() {
        keyStore().deleteEntry(alias)
        file.delete()
        check(!hasRecord())
    }
}
