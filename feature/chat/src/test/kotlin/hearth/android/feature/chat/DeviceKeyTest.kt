package hearth.android.feature.chat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** AES-GCM with a key held in memory: stands in for the Android Keystore (its non-exportable key is checked on the emulator). */
class MemSealer(private var key: ByteArray? = ByteArray(32) { (it * 7 + 1).toByte() }) : Sealer {
    var deleted = false
    override fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key!!, "AES")); updateAAD(aad) }
        return c.iv + c.doFinal(plain)
    }
    override fun open(sealed: ByteArray, aad: ByteArray): ByteArray {
        val k = key ?: throw DeviceKeyGone()
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, sealed, 0, 12)); updateAAD(aad) }
        return c.doFinal(sealed, 12, sealed.size - 12)
    }
    override fun delete() { deleted = true; key = null }
    fun loseKey() { key = null }
    fun replaceKey() { key = ByteArray(32) { (it * 11 + 5).toByte() } }
}

class DeviceKeyTest {
    @get:Rule val tmp = TemporaryFolder()
    private val aad = "test".toByteArray()
    private fun keys(sealer: Sealer = MemSealer(), name: String = "k.devkey") = WrappedDeviceKeys(File(tmp.root, name), sealer, aad)
    private val key = ByteArray(32) { (it + 100).toByte() }

    @Test fun absentMeansNull() { val k = keys(); assertFalse(k.present()); assertNull(k.load()) }

    @Test fun aKeyIsWrappedKeptAndReadBackWithoutTyping() {
        val k = keys(); k.save(key)
        assertTrue(k.present())
        assertArrayEquals(key, k.load())
        // a new object over the same file (the process was killed and started again)
        assertArrayEquals(key, WrappedDeviceKeys(File(tmp.root, "k.devkey"), MemSealer(), aad).load())
    }

    @Test fun theFileHoldsNeitherTheKeyNorAnythingLikeIt() {
        keys().save(key)
        val bytes = File(tmp.root, "k.devkey").readBytes()
        assertEquals(12 + 32 + 16, bytes.size)
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains(String(key, Charsets.ISO_8859_1)))
    }

    @Test fun aLostKeystoreKeyIsGoneNotAnError() {
        val s = MemSealer(); val k = keys(s); k.save(key)
        s.loseKey()
        try { k.load(); fail() } catch (e: DeviceKeyGone) { }
        // another Keystore key (an app reinstalled with the file restored) does not open it either
        s.replaceKey()
        try { k.load(); fail() } catch (e: DeviceKeyGone) { }
    }

    @Test fun aChangedFileOrAnotherNameIsGone() {
        val k = keys(); k.save(key)
        val f = File(tmp.root, "k.devkey"); val b = f.readBytes(); b[20] = (b[20].toInt() xor 1).toByte(); f.writeBytes(b)
        try { k.load(); fail() } catch (e: DeviceKeyGone) { }
        // the AAD binds the file to its own account: another account's blob does not open under this one's name
        val other = WrappedDeviceKeys(File(tmp.root, "o.devkey"), MemSealer(), "other".toByteArray()); other.save(key)
        File(tmp.root, "o.devkey").copyTo(f, overwrite = true)
        try { k.load(); fail() } catch (e: DeviceKeyGone) { }
        f.writeBytes(ByteArray(5))
        try { k.load(); fail() } catch (e: DeviceKeyGone) { }
    }

    @Test fun savingAgainReplacesAndDeleteRemovesFileAndKeystoreKey() {
        val s = MemSealer(); val k = keys(s); k.save(key)
        val k2 = ByteArray(32) { 9 }; k.save(k2); assertArrayEquals(k2, k.load())
        k.delete()
        assertFalse(k.present()); assertTrue(s.deleted); assertNull(k.load())
    }

    @Test fun onlyThirtyTwoBytesAreKept() { try { keys().save(ByteArray(16)); fail() } catch (e: IllegalArgumentException) { } }

    @Test fun theAccountsFilesAreNamedByHashNotAddress() {
        assertFalse(ChatFiles.hash("ann@example.com").contains("ann"))
        assertNotNull(ChatFiles.keyAlias("example.com", "ann@example.com")); assertTrue(ChatFiles.keyAlias("example.com", "Ann@Example.com") == ChatFiles.keyAlias("example.com", "ann@example.com"))
    }
}
