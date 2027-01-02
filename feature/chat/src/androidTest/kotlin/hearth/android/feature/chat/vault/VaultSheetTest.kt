package hearth.android.feature.chat.vault

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The four words and the recovery sheet, kept for the Vault's enrolment (step V2b) and unwired from chat: their code still
 * works -- the core's words, the printed sheet and its QR, the password-manager save -- so the tests stay.
 */
@RunWith(AndroidJUnit4::class)
class VaultSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val list by lazy { com.silverliningsllc.hearth.chat.core.passcodeWordlist() }
    private fun text(seed: Int): String = (0 until 4).joinToString(" ") { list[(seed * 1931 + it * 1013 + 7) % list.size] }

    @Test fun theCoreMakesFourWordsAndTheSheetHoldsThemAndAQrThatReadsBackAsThePayload() {
        assertEquals(4, VaultWords.generate().size)
        val words = text(7).split(" ")
        val sheet = VaultWords.sheet(words, "ann@example.com", "2026-12-31")
        assertEquals("hearth-words:v1:" + words.joinToString("-"), sheet.qrPayload)
        val bmp = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }
        SheetDraw.draw(Canvas(bmp), 595f, sheet)
        val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bmp.width, bmp.height, px))))
        assertEquals("the QR on the sheet reads back as exactly the payload", sheet.qrPayload, read.text)
        val pdf = SheetDraw.pdfBytes(sheet)
        assertEquals("%PDF", String(pdf, 0, 4)); assertTrue(pdf.size > 1000)
        assertEquals(words, com.silverliningsllc.hearth.chat.core.parseRecoveryQr(read.text))
        assertEquals(words.joinToString(" "), VaultWords.normalise(words.joinToString("-").uppercase()))
    }

    @Test fun savingWithNoPasswordManagerCopiesTheWordsMarkedSensitiveAndSaysSo() {
        var result: SaveResult? = null
        compose.runOnIdle { }
        runBlocking { result = SystemRecoveryActions.save(compose.activity, "ann@example.com", text(3)) }
        assertNotNull(result)
        if (result == SaveResult.COPIED) {
            var clip: String? = null
            compose.activity.runOnUiThread {
                val cm = compose.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clip = cm.primaryClip?.getItemAt(0)?.text?.toString()
                if (android.os.Build.VERSION.SDK_INT >= 33) assertTrue(cm.primaryClipDescription?.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE) == true)
                cm.clearPrimaryClip()
            }
            compose.waitUntil(5_000) { clip != null }
            assertEquals(text(3), clip)
        }
    }
}
