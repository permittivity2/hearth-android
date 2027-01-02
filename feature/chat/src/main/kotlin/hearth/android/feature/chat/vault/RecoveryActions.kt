package hearth.android.feature.chat.vault

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.CreateCredentialCancellationException
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.FileOutputStream

/**
 * What the two buttons of the words screen do. Behind an interface so the UI tests can look at what was asked without
 * a password manager or a printer on the emulator; [SystemRecoveryActions] is the real thing.
 */
interface RecoveryActions {
    /** "Save to password manager": the system's save sheet for a password held by [address] with the words as the password. */
    suspend fun save(activity: Activity, address: String, line: String): SaveResult
    /** "Print recovery sheet": the system print dialog (which also offers "Save as PDF"). */
    fun print(activity: Activity, sheet: RecoverySheetData)
}

enum class SaveResult { SAVED, CANCELLED, COPIED }

val LocalRecoveryActions = staticCompositionLocalOf<RecoveryActions> { SystemRecoveryActions }

object SystemRecoveryActions : RecoveryActions {
    /**
     * Android's Credential Manager (androidx.credentials: the platform's own on Android 14+, Google Play services'
     * on older phones) hands the password to whichever password manager the person chose (Google, 1Password,
     * Bitwarden ...). The words are the "password", the account's address the "user name". Where no provider takes it
     * (an emulator, a phone without one) nothing reliable exists: the words go to the clipboard marked sensitive and
     * the screen says so. Never to a Hearth note, a file or a share sheet that lists chat apps.
     */
    override suspend fun save(activity: Activity, address: String, line: String): SaveResult = try {
        CredentialManager.create(activity).createCredential(activity, CreatePasswordRequest(id = address, password = line))
        SaveResult.SAVED
    } catch (e: CreateCredentialCancellationException) {
        SaveResult.CANCELLED
    } catch (e: Throwable) {
        copySensitive(activity, line)
        SaveResult.COPIED
    }

    private fun copySensitive(context: Context, line: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("Hearth chat words", line)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
    }

    override fun print(activity: Activity, sheet: RecoverySheetData) {
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        pm.print("Hearth chat recovery sheet", SheetPrintAdapter(activity, sheet), PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
    }
}

/** One page: the title, the four words large, the QR of the payload, the warning, the date and the address. */
class SheetPrintAdapter(private val context: Context, private val sheet: RecoverySheetData) : PrintDocumentAdapter() {
    private var pdf: PrintedPdfDocument? = null

    override fun onLayout(old: PrintAttributes?, attrs: PrintAttributes, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
        pdf = PrintedPdfDocument(context, attrs)
        if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
        cb.onLayoutFinished(PrintDocumentInfo.Builder("hearth-chat-recovery-sheet.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(1).build(), true)
    }

    override fun onWrite(pages: Array<out PageRange>?, out: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
        val doc = pdf ?: run { cb.onWriteFailed("no document"); return }
        try {
            val page = doc.startPage(0)
            SheetDraw.draw(page.canvas, page.info.contentRect.width().toFloat(), sheet)
            doc.finishPage(page)
            FileOutputStream(out.fileDescriptor).use { doc.writeTo(it) }
            cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: Exception) {
            cb.onWriteFailed(e.javaClass.simpleName)
        } finally {
            doc.close(); pdf = null
        }
    }
}

/** Draws the sheet on any canvas (the printed page, a PDF the tests write, a bitmap). Nothing is stored or logged. */
object SheetDraw {
    fun draw(canvas: Canvas, width: Float, s: RecoverySheetData): Float {
        val margin = 48f
        val inner = width - 2 * margin
        var y = 72f
        val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; typeface = Typeface.DEFAULT_BOLD }
        canvas.drawText(s.title, margin, y, title)
        y += 56f
        val word = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; typeface = Typeface.MONOSPACE }
        s.words.forEachIndexed { i, w -> canvas.drawText("${i + 1}.  $w", margin, y, word); y += 44f }
        y += 16f
        val side = minOf(inner, 220f)
        drawQr(canvas, SheetContent.qr(s), margin, y, side)
        y += side + 28f
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f }
        for (text in listOf(s.warning, s.madeOn)) {
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, body, inner.toInt()).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            canvas.save(); canvas.translate(margin, y); layout.draw(canvas); canvas.restore()
            y += layout.height + 14f
        }
        return y
    }

    private fun drawQr(canvas: Canvas, text: String, x: Float, y: Float, side: Float) {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 1))
        val cell = side / m.width
        val p = Paint().apply { color = android.graphics.Color.BLACK; isAntiAlias = false }
        for (cy in 0 until m.height) for (cx in 0 until m.width) if (m[cx, cy]) canvas.drawRect(x + cx * cell, y + cy * cell, x + (cx + 1) * cell, y + (cy + 1) * cell, p)
    }

    /** The sheet as a PDF file's bytes (the tests' look at what prints; the print path uses the same drawing). */
    fun pdfBytes(s: RecoverySheetData): ByteArray {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        draw(page.canvas, 595f, s)
        doc.finishPage(page)
        return java.io.ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }
}
