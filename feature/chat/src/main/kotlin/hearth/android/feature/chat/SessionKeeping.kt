package hearth.android.feature.chat

import android.os.Build
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.silverliningsllc.hearth.chat.core.BootIdProvider
import com.silverliningsllc.hearth.chat.core.RollbackFloor
import com.silverliningsllc.hearth.chat.core.SessionKeys
import kotlinx.serialization.Serializable
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * An AES-256-GCM key in the Android Keystore that never leaves it, for the small values the chat keeps beside its
 * store: the session secret of a daily/weekly unlock and the rollback floor. No user authentication (the app's own
 * passcode is the gate); [unlockedDeviceRequired] where the value is only ever used while the person is at the phone.
 */
class KeystoreBox(private val alias: String, private val unlockedDeviceRequired: Boolean) {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KeystoreSecret.KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
        if (unlockedDeviceRequired && Build.VERSION.SDK_INT >= 28) b.setUnlockedDeviceRequired(true)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KeystoreSecret.KEYSTORE).run { init(b.build()); generateKey() }
    }

    /** iv || ciphertext, the [aad] bound in (a value cannot be moved to another name or boot). */
    fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()); updateAAD(aad) }
        return c.iv + c.doFinal(plain)
    }

    fun open(sealed: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)); updateAAD(aad) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    fun delete() { runCatching { KeyStore.getInstance(KeystoreSecret.KEYSTORE).apply { load(null) }.deleteEntry(alias) } }
}

/**
 * Where the daily/weekly window's session secret lives (hearth-chat-core 0.1.2 `SessionKeys`): a no-backup file beside
 * the store holding, per name, the secret sealed by a Keystore AES key ([KeystoreBox], `setUnlockedDeviceRequired`)
 * with the boot id and a deadline on the boot clock (`SystemClock.elapsedRealtime`, which a changed wall clock does not
 * move). `get` answers nothing -- and deletes the entry -- once the boot id differs (a restart: the passcode is asked,
 * Gardner's rule) or the deadline passed. So the window survives the app's process being killed, never a restart, and
 * the secret is useless off this phone (the Keystore key) and after the deadline (the store asks for it at resume and
 * checks it). Never throws: a failure answers "nothing kept", which only asks for the passcode.
 */
class AndroidSessionKeys(
    private val file: File,
    private val box: KeystoreBox,
    private val boot: BootIdProvider,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : SessionKeys {
    @Serializable private data class Entry(val boot: String, val until: Long, val sealed: String)

    private fun read(): MutableMap<String, Entry> = runCatching {
        RecordJson.decodeFromString<Map<String, Entry>>(file.readText()).toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun write(m: Map<String, Entry>) {
        runCatching {
            if (m.isEmpty()) { file.delete(); return }
            val tmp = File(file.path + ".tmp")
            tmp.writeText(RecordJson.encodeToString(m))
            tmp.renameTo(file)
        }
    }

    private fun aad(name: String, bootId: String) = "hearth-chat-session|$name|$bootId".toByteArray()

    @Synchronized override fun put(name: String, secret: ByteArray, ttlMs: ULong) {
        runCatching {
            val b = boot.bootId()
            val until = now() + ttlMs.toLong().coerceAtMost(8L * 24 * 3600 * 1000)
            val m = read()
            m[name] = Entry(b, until, Base64.getEncoder().encodeToString(box.seal(secret, aad(name, b))))
            write(m)
        }
    }

    @Synchronized override fun get(name: String): ByteArray? = runCatching {
        val m = read()
        val e = m[name] ?: return null
        val b = boot.bootId()
        if (e.boot != b || now() > e.until) { m.remove(name); write(m); return null }
        box.open(Base64.getDecoder().decode(e.sealed), aad(name, b))
    }.getOrNull()

    @Synchronized override fun remove(name: String) { runCatching { val m = read(); if (m.remove(name) != null) write(m) } }

    fun forget() { runCatching { file.delete() }; box.delete() }
}

/**
 * The rollback floor (0.1.2 `RollbackFloor`, optional): the highest store generation seen, sealed by a Keystore key in a
 * no-backup file. A store file older than it (a restored copy) is refused as changed outside the app. A missing or
 * unreadable floor answers 0 (no check), never a wrong high number; the floor goes with the store (forget, erase).
 */
class AndroidRollbackFloor(private val file: File, private val box: KeystoreBox) : RollbackFloor {
    private val aad = "hearth-chat-floor".toByteArray()
    @Synchronized override fun floor(): ULong = runCatching {
        if (!file.exists()) return 0u
        String(box.open(file.readBytes(), aad)).toULong()
    }.getOrDefault(0u)

    @Synchronized override fun setFloor(generation: ULong) {
        runCatching {
            if (generation <= floor()) return
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(box.seal(generation.toString().toByteArray(), aad))
            tmp.renameTo(file)
        }
    }

    fun forget() { runCatching { file.delete() }; box.delete() }
}
