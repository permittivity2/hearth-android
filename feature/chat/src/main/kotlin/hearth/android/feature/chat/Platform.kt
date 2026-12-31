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
class KeystoreSecret(private val alias: String) : DeviceSecret {
    /** Whether the key lives in StrongBox (a separate secure chip), for the settings' facts; null until first used. */
    @Volatile var strongBox: Boolean? = null
        private set

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        fun spec(strong: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setIsStrongBoxBacked(strong)
            .setUserAuthenticationRequired(false)
            .build()
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE)
        return try {
            g.init(spec(true)); g.generateKey().also { strongBox = true }
        } catch (e: StrongBoxUnavailableException) {
            g.init(spec(false)); g.generateKey().also { strongBox = false }
        } catch (e: java.security.ProviderException) {
            // some phones throw a plain ProviderException for StrongBox they do not have
            g.init(spec(false)); g.generateKey().also { strongBox = false }
        }
    }

    override fun mix(challenge: ByteArray): ByteArray = try {
        Mac.getInstance("HmacSHA256").run { init(key()); doFinal(challenge) }
    } catch (e: Exception) {
        // the reason names the kind of failure only: never a key, never the challenge
        throw PlatformException.Failed("the Android Keystore: ${e.javaClass.simpleName}")
    }

    /** "Forget chat on this phone": the key goes with the store. */
    fun delete() {
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(alias) }
    }

    companion object {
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
object ChatFiles {
    fun dir(context: Context, realm: String): File = File(context.noBackupFilesDir, "chat/" + safe(realm)).also { it.mkdirs() }
    fun store(context: Context, realm: String, address: String): File = File(dir(context, realm), hash(address.lowercase()) + ".store")
    fun keyAlias(realm: String, address: String): String = "hearth-chat-" + hash(realm.lowercase() + "|" + address.lowercase())
    /** The store file and its Keystore key gone (an account detached; the store is unreadable without the key anyway). */
    fun erase(context: Context, realm: String, address: String) {
        runCatching { store(context, realm, address).delete() }
        KeystoreSecret(keyAlias(realm, address)).delete()
    }
    private fun safe(s: String) = s.lowercase().replace(Regex("[^a-z0-9.-]"), "_")
    internal fun hash(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
