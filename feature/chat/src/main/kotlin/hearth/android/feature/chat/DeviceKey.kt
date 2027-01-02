package hearth.android.feature.chat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The chat store's key on this phone (Vault model, decision 1): 32 random bytes from the core (`generateDeviceKey`),
 * WRAPPED by a non-exportable Android Keystore AES-GCM key and kept as one small file beside the store. Nobody types
 * anything. The Keystore key needs no user authentication (the Entry Code is the app's own gate) and lives in StrongBox
 * or the TEE where the phone has one. A copy of the files without this phone's Keystore opens nothing.
 */
interface DeviceKeys {
    /** The wrapped key file is there. */
    fun present(): Boolean
    /** The 32 bytes, or null when no wrapped key exists; throws [DeviceKeyGone] when it exists but cannot be unwrapped. */
    fun load(): ByteArray?
    /** Wraps [key] and keeps it (replacing any earlier one). The caller zeroes its own copy. */
    fun save(key: ByteArray)
    /** The wrapped file and the Keystore key both go. */
    fun delete()
}

/** The wrapped key is missing or no longer opens (an app restore, a Keystore reset): the chat here cannot be opened. */
class DeviceKeyGone(message: String = "this phone's key for chat is gone") : Exception(message)

/** Seals and opens small values: the seam between the wrapping logic and the Android Keystore (tests use a plain one). */
interface Sealer {
    fun seal(plain: ByteArray, aad: ByteArray): ByteArray
    fun open(sealed: ByteArray, aad: ByteArray): ByteArray
    fun delete()
}

/** The Android Keystore's AES-256-GCM key, non-exportable, StrongBox when available. */
class KeystoreSealer(private val alias: String) : Sealer {
    @Volatile var strongBox: Boolean? = null
        private set

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        fun spec(strong: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256)
            .setUserAuthenticationRequired(false).setIsStrongBoxBacked(strong).build()
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        return try { g.init(spec(true)); g.generateKey().also { strongBox = true } }
        catch (e: StrongBoxUnavailableException) { g.init(spec(false)); g.generateKey().also { strongBox = false } }
        catch (e: java.security.ProviderException) { g.init(spec(false)); g.generateKey().also { strongBox = false } }
    }

    /** iv || ciphertext, the [aad] bound in. */
    override fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()); updateAAD(aad) }
        return c.iv + c.doFinal(plain)
    }

    override fun open(sealed: ByteArray, aad: ByteArray): ByteArray {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        // never make a fresh key just to fail with it: an absent Keystore key is "gone"
        val k = (ks.getKey(alias, null) as? SecretKey) ?: throw DeviceKeyGone()
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, sealed, 0, 12)); updateAAD(aad) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    override fun delete() { runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias) } }

    companion object { const val KEYSTORE = "AndroidKeyStore" }
}

/** The wrapped key in one file: `iv || GCM(key)`, the file's name bound in as the AAD. */
class WrappedDeviceKeys(private val file: File, private val sealer: Sealer, private val aad: ByteArray) : DeviceKeys {
    override fun present(): Boolean = file.isFile && file.length() > 0

    override fun load(): ByteArray? {
        if (!present()) return null
        return try {
            val k = sealer.open(file.readBytes(), aad)
            if (k.size != 32) throw DeviceKeyGone()
            k
        } catch (e: DeviceKeyGone) { throw e } catch (e: Exception) { throw DeviceKeyGone() }
    }

    @Synchronized override fun save(key: ByteArray) {
        require(key.size == 32) { "a device key is 32 bytes" }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(sealer.seal(key, aad))
        if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) throw java.io.IOException("could not keep the chat key") }
    }

    override fun delete() { runCatching { file.delete() }; runCatching { File(file.path + ".tmp").delete() }; sealer.delete() }
}

/**
 * Where one account's chat lives on this phone: `noBackupFilesDir/chat/<realm>/<account>.store`, the wrapped device key
 * `.devkey` beside it -- never in Auto Backup or a phone-to-phone transfer (the app's data-extraction rules say so too).
 * Names are hashed so the address is not a file name.
 */
object ChatFiles {
    fun dir(context: Context, realm: String): File = File(context.noBackupFilesDir, "chat/" + safe(realm)).also { it.mkdirs() }
    fun store(context: Context, realm: String, address: String): File = File(dir(context, realm), hash(address.lowercase()) + ".store")
    fun keyFile(context: Context, realm: String, address: String): File = File(dir(context, realm), hash(address.lowercase()) + ".devkey")
    fun keyAlias(realm: String, address: String): String = "hearth-chat-dk-" + hash(realm.lowercase() + "|" + address.lowercase())
    fun deviceKeys(context: Context, realm: String, address: String): DeviceKeys =
        WrappedDeviceKeys(keyFile(context, realm, address), KeystoreSealer(keyAlias(realm, address)), ("hearth-chat-device-key|" + keyAlias(realm, address)).toByteArray())

    /** The store file, its wrapped key and the Keystore key gone (an account detached; a reset; "Forget chat on this phone"). */
    fun erase(context: Context, realm: String, address: String) {
        runCatching { store(context, realm, address).delete() }
        deviceKeys(context, realm, address).delete()
        // the files of the passcode releases (0.17.0 to 0.18.0), if they are still there
        val h = hash(address.lowercase())
        listOf(".key-made", ".session", ".floor").forEach { runCatching { File(dir(context, realm), h + it).delete() } }
        for (suffix in listOf("", "-session", "-floor")) runCatching { KeyStore.getInstance(KeystoreSealer.KEYSTORE).apply { load(null) }.deleteEntry("hearth-chat-" + hash(realm.lowercase() + "|" + address.lowercase()) + suffix) }
    }
    private fun safe(s: String) = s.lowercase().replace(Regex("[^a-z0-9.-]"), "_")
    internal fun hash(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
