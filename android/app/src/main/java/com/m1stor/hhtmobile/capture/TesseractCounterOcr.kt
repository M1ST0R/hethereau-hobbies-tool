package com.m1stor.hhtmobile.capture

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/**
 * Single-line, digits-only recognizer for HHT's two fixed HUD counters.
 *
 * The caller owns thread confinement: every method must be invoked on the same
 * dedicated OCR worker because TessBaseAPI is not thread-safe.
 */
internal class TesseractCounterOcr(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    @Volatile private var api: TessBaseAPI? = null
    @Volatile private var stopRequested = false
    private var closed = false

    data class ResultText(
        val text: String,
        val confidence: Int,
    )

    fun recognize(bitmap: Bitmap): ResultText {
        check(!closed) { "Tesseract OCR is closed" }
        check(!bitmap.isRecycled) { "OCR bitmap is recycled" }

        val engine = api ?: initialize()
        if (stopRequested) throw InterruptedException("Tesseract recognition cancelled before image setup")
        engine.setImage(bitmap)
        if (stopRequested) throw InterruptedException("Tesseract recognition cancelled before recognition")

        // getUTF8Text() alone is a blocking native call that TessBaseAPI.stop()
        // cannot interrupt. Prime recognition through interruptible hOCR first;
        // the subsequent UTF-8 read reuses the already recognized result.
        engine.getHOCRText(0)
        if (stopRequested) throw InterruptedException("Tesseract recognition cancelled")
        val text = engine.getUTF8Text().orEmpty().trim()
        if (stopRequested) throw InterruptedException("Tesseract recognition cancelled")
        return ResultText(text, engine.meanConfidence())
    }

    private fun initialize(): TessBaseAPI {
        val dataDirectory = ensureEnglishModel()
        val engine = TessBaseAPI()
        val initialized = try {
            engine.init(
                dataDirectory.absolutePath,
                LANGUAGE,
                TessBaseAPI.OEM_LSTM_ONLY
            )
        } catch (error: Throwable) {
            engine.recycle()
            throw IllegalStateException("Tesseract initialization failed", error)
        }

        if (!initialized) {
            engine.recycle()
            throw IllegalStateException("Tesseract could not load the English OCR model")
        }

        try {
            check(engine.setVariable("tessedit_char_whitelist", CHARACTER_WHITELIST)) {
                "Tesseract rejected the numeric character whitelist"
            }
            check(engine.setVariable("classify_bln_numeric_mode", "1")) {
                "Tesseract rejected numeric mode"
            }
            engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
        } catch (error: Throwable) {
            engine.recycle()
            throw error
        }

        api = engine
        return engine
    }

    private fun ensureEnglishModel(): File {
        val root = File(appContext.filesDir, MODEL_DIRECTORY)
        val tessdata = File(root, "tessdata")
        check(tessdata.exists() || tessdata.mkdirs()) {
            "Could not create Tesseract tessdata directory"
        }

        val model = File(tessdata, "$LANGUAGE.traineddata")
        val revision = File(tessdata, MODEL_REVISION_FILE)
        if (!model.isFile || revision.takeIf { it.isFile }?.readText()?.trim() != MODEL_REVISION) {
            val temporary = File(tessdata, "$LANGUAGE.traineddata.part")
            try {
                appContext.assets.open(MODEL_ASSET).use { input ->
                    temporary.outputStream().buffered().use { output ->
                        input.copyTo(output)
                    }
                }
                check(temporary.length() > MIN_MODEL_BYTES) {
                    "Bundled Tesseract model is missing or incomplete"
                }
                if (model.exists()) check(model.delete()) {
                    "Could not replace the previous Tesseract model"
                }
                check(temporary.renameTo(model)) {
                    "Could not publish the Tesseract model"
                }
                revision.writeText(MODEL_REVISION)
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        }

        return root
    }

    /**
     * Clears a previous operation's cancellation flag. Call exactly once at
     * the start of each OCR frame, before scheduling its watchdog.
     */
    fun beginOperation() {
        stopRequested = false
    }

    /**
     * May be called from the capture thread while getHOCRText() is running.
     * Tesseract4Android exposes this specifically as the cross-thread
     * cancellation mechanism for an active recognition.
     */
    fun stop() {
        stopRequested = true
        runCatching { api?.stop() }
    }

    override fun close() {
        if (closed) return
        closed = true
        api?.recycle()
        api = null
    }

    private companion object {
        const val LANGUAGE = "eng"
        const val CHARACTER_WHITELIST = "0123456789/"
        const val MODEL_DIRECTORY = "hht-tesseract"
        const val MODEL_ASSET = "tessdata/eng.traineddata"
        const val MODEL_REVISION_FILE = ".hht-model-revision"
        const val MODEL_REVISION = "tessdata_fast-4.0.0-eng"
        const val MIN_MODEL_BYTES = 1_000_000L
    }
}
