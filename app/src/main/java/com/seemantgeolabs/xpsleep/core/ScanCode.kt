package com.seemantgeolabs.xpsleep.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.oned.MultiFormatOneDReader
import com.google.zxing.qrcode.QRCodeReader
import java.security.MessageDigest
import java.util.Base64

/** Keep the original QR and NFC fingerprints. A barcode must also match the saved format. */
internal object ScanCode {
    private val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(
        BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E,
        BarcodeFormat.CODE_39, BarcodeFormat.CODE_128,
    ))

    fun tag(id: ByteArray): String? = if (id.isEmpty()) null else
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(id))

    /** Camera2 may pad every row except the last. The caller owns the original luminance plane. */
    fun camera(kind: Challenge, data: ByteArray, width: Int, height: Int, stride: Int): String? {
        if (!kind.usesCamera || width !in 1..stride || height < 1) return null
        if ((height - 1L) * stride + width > data.size) return null
        val result = decode(kind, data, width, height, stride)
        if (result != null || kind != Challenge.BARCODE) return result
        // A portrait camera may present vertical bars as horizontal lines.
        val rotated = ByteArray(width * height)
        try {
            for (y in 0 until height) for (x in 0 until width) {
                rotated[(width - 1 - x) * height + y] = data[y * stride + x]
            }
            return decode(kind, rotated, height, width, height)
        } finally {
            rotated.fill(0)
        }
    }

    private fun decode(kind: Challenge, data: ByteArray, width: Int, height: Int, stride: Int): String? {
        val source = PlanarYUVLuminanceSource(data, stride, height, 0, 0, width, height, false)
        val image = BinaryBitmap(HybridBinarizer(source))
        val result = try {
            if (kind == Challenge.QR) QRCodeReader().decode(image) else MultiFormatOneDReader(hints).decode(image, hints)
        } catch (_: ReaderException) {
            return null
        }
        val text = result.text
        if (text.isNullOrEmpty()) return null
        val bytes = (if (kind == Challenge.QR) text else "${result.barcodeFormat.name}:$text").toByteArray()
        return try { tag(bytes) } finally { bytes.fill(0) }
    }
}
