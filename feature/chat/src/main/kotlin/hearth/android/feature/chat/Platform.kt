package hearth.android.feature.chat

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.silverliningsllc.hearth.chat.core.BootIdProvider
import com.silverliningsllc.hearth.chat.core.DeviceSecret
import com.silverliningsllc.hearth.chat.core.PlatformException
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * The device half of the chat store's key (Gardner, 2026-12-30: the app's own encryption on top of the phone's): an
 * HMAC-SHA-256 key in the Android Keystore -- StrongBox where the phone has one, else the TEE -- that never leaves it
 * and needs no prompt. `mix(challenge)` = HMAC(key, challenge). A copy of the store file without this phone's Keystore
 * cannot be opened, whatever the passcode. Losing the key (the app reinstalled, the Keystore reset) makes the store
 * unreadable: that is the point.
 */
class KeystoreSecret(
    private val alias: String,
    /**
     * A small file beside the store, written when this phone's key is made (or first seen). If it is there and the
     * Keystore has no key, the key is GONE (a restore, a Keystore reset, a screen-lock change on some phones): then no
     * new key is made -- a new one would make every right passcode look wrong and could set off erase-after-N --
     * and [mix] fails with [KEY_GONE], which the store answers as `Platform` without counting an attempt.
     */
    private val marker: File? = null,
) : DeviceSecret {
    /** Whether the key lives in StrongBox (a separate secure chip), for the settings' facts; null until first used. */
    @Volatile var strongBox: Boolean? = null
        private set

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { k -> markMade(); return k }
        if (KeyPresence.gone(keyExists = false, markerExists = marker?.exists() == true)) throw KeyGoneException()
        fun spec(strong: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setIsStrongBoxBacked(strong)
            .setUserAuthenticationRequired(false)
            .build()
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE)
        return try {
            g.init(spec(true)); g.generateKey().also { strongBox = true; markMade() }
        } catch (e: StrongBoxUnavailableException) {
            g.init(spec(false)); g.generateKey().also { strongBox = false; markMade() }
        } catch (e: java.security.ProviderException) {
            // some phones throw a plain ProviderException for StrongBox they do not have
            g.init(spec(false)); g.generateKey().also { strongBox = false; markMade() }
        }
    }

    private fun markMade() { marker?.let { m -> if (!m.exists()) runCatching { m.parentFile?.mkdirs(); m.writeText("hearth-chat device key\n") } } }

    /** The key is gone while the store's marker says one was made (see [marker]). */
    fun isGone(): Boolean = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        KeyPresence.gone(keyExists = ks.containsAlias(alias), markerExists = marker?.exists() == true)
    }.getOrDefault(false)

    override fun mix(challenge: ByteArray): ByteArray = try {
        Mac.getInstance("HmacSHA256").run { init(key()); doFinal(challenge) }
    } catch (e: KeyGoneException) {
        throw PlatformException.Failed(KEY_GONE)
    } catch (e: Exception) {
        // the reason names the kind of failure only: never a key, never the challenge
        throw PlatformException.Failed("the Android Keystore: ${e.javaClass.simpleName}")
    }

    /** "Forget chat on this phone": the key goes with the store (and its marker). */
    fun delete() {
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias) }
        marker?.delete()
    }

    private class KeyGoneException : Exception()

    companion object {
        /** The reason a gone key is answered with (the store says `Platform(reason)`). */
        const val KEY_GONE = "this phone's secure key for chat is gone"
        const val KEYSTORE = "AndroidKeyStore"
    }
}

/**
 * The boot session the cached unlock is bound to: the same while the phone is up, new at every restart, so the first
 * open after a restart always asks for the passcode. `Settings.Global.BOOT_COUNT` (a counter: the safe kind); where a
 * phone does not give it, the boot time to the minute (a clock change moves it, which only asks for the passcode once
 * more -- the safe direction).
 */
class AndroidBootId(context: Context) : BootIdProvider {
    private val resolver = context.applicationContext.contentResolver
    override fun bootId(): String = try {
        "bc:" + Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT)
    } catch (e: Exception) {
        try {
            "bt:" + (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 60_000
        } catch (e2: Exception) {
            throw PlatformException.Failed("the boot id: ${e2.javaClass.simpleName}")
        }
    }
}

/**
 * Where one account's chat lives on this phone: `noBackupFilesDir/chat/<realm>/<account>.store` -- never in Auto
 * Backup or a device-to-device transfer (the app's data-extraction rules say so too), and the Keystore alias of its
 * device key. Names are hashed so the account's address is not a file name.
 */
/** Pure: is the device key gone (a marker says one was made, the Keystore has none)? */
object KeyPresence {
    fun gone(keyExists: Boolean, markerExists: Boolean): Boolean = !keyExists && markerExists
    /** What the screen says then. */
    const val WORDS = "This phone's secure key is gone (restored, or its screen lock changed?). The chat on this phone cannot be opened: set chat up again."
}

object ChatFiles {
    fun dir(context: Context, realm: String): File = File(context.noBackupFilesDir, "chat/" + safe(realm)).also { it.mkdirs() }
    fun store(context: Context, realm: String, address: String): File = File(dir(context, realm), hash(address.lowercase()) + ".store")
    /** The marker that this account's device key was made on this phone ([KeystoreSecret]). */
    fun keyMarker(context: Context, realm: String, address: String): File = File(dir(context, realm), hash(address.lowercase()) + ".key-made")
    fun secret(context: Context, realm: String, address: String) = KeystoreSecret(keyAlias(realm, address), keyMarker(context, realm, address))
    /** The daily/weekly window's session secret (0.1.2), per boot, sealed by its own Keystore key. */
    fun sessionKeys(context: Context, realm: String, address: String, boot: BootIdProvider) =
        AndroidSessionKeys(File(dir(context, realm), hash(address.lowercase()) + ".session"), KeystoreBox(keyAlias(realm, address) + "-session", unlockedDeviceRequired = true), boot)
    /** The highest store generation seen (0.1.2): a rolled-back store file is refused. */
    fun rollbackFloor(context: Context, realm: String, address: String) =
        AndroidRollbackFloor(File(dir(context, realm), hash(address.lowercase()) + ".floor"), KeystoreBox(keyAlias(realm, address) + "-floor", unlockedDeviceRequired = false))
    fun keyAlias(realm: String, address: String): String = "hearth-chat-" + hash(realm.lowercase() + "|" + address.lowercase())
    /** The store file and its Keystore key gone (an account detached; the store is unreadable without the key anyway). */
    fun erase(context: Context, realm: String, address: String) {
        runCatching { store(context, realm, address).delete() }
        secret(context, realm, address).delete()
        sessionKeys(context, realm, address, AndroidBootId(context)).forget()
        rollbackFloor(context, realm, address).forget()
    }
    private fun safe(s: String) = s.lowercase().replace(Regex("[^a-z0-9.-]"), "_")
    internal fun hash(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
