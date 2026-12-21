package dev.cluvex.zedsecure.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer

/** Shared real-image decoder for camera frames and imported QR images. */
object QrLuminanceDecoder {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    fun decode(initial: LuminanceSource): String? {
        var source = initial
        repeat(if (initial.isRotateSupported) 4 else 1) {
            decodeOrientation(source)?.let { return it }
            if (source.isRotateSupported) source = source.rotateCounterClockwise()
        }
        return null
    }

    private fun decodeOrientation(source: LuminanceSource): String? {
        val candidates = listOf(source, source.invert())
        for (candidate in candidates) {
            val bitmaps = listOf(
                BinaryBitmap(HybridBinarizer(candidate)),
                BinaryBitmap(GlobalHistogramBinarizer(candidate)),
            )
            for (bitmap in bitmaps) {
                val reader = MultiFormatReader().apply { setHints(hints) }
                val result = runCatching { reader.decodeWithState(bitmap).text }.getOrNull()
                reader.reset()
                if (!result.isNullOrBlank()) return result
            }
        }
        return null
    }
}
