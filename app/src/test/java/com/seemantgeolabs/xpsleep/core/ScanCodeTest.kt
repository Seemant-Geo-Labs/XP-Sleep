package com.seemantgeolabs.xpsleep.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class ScanCodeTest {
    private val width = 480
    private val height = 320
    private val stride = width + 16

    private fun frame(text: String, format: BarcodeFormat, margin: Int? = null): ByteArray {
        val hints = margin?.let { mapOf(EncodeHintType.MARGIN to it) }
        val image = MultiFormatWriter().encode(text, format, width, height, hints)
        val data = ByteArray((height - 1) * stride + width) { -1 }
        for (y in 0 until height) for (x in 0 until width) if (image[x, y]) data[y * stride + x] = 0
        return data
    }

    private fun ByteArray.rotate() = ByteArray(width * height) { i ->
        val x = i % height
        val y = i / height
        this[(height - x - 1) * stride + y]
    }

    private fun scan(data: ByteArray, kind: Challenge) = ScanCode.camera(kind, data, width, height, stride)

    @Test fun anEmptyButReadableQrCodeCannotBecomeADismissalTask() {
        val matrix = Encoder.encode("", ErrorCorrectionLevel.M).matrix
        val data = ByteArray(stride * height) { -1 }
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y].toInt() == 0) continue
            for (row in 0 until 8) {
                val offset = (48 + y * 8 + row) * stride + 48 + x * 8
                data.fill(0, offset, offset + 8)
            }
        }
        val source = PlanarYUVLuminanceSource(data, stride, height, 0, 0, width, height, false)
        assertEquals("", QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
        assertNull(scan(data, Challenge.QR))
    }

    @Test fun originalQrAndNfcFingerprintsRemainUsable() {
        val text = "https://example.invalid/dont-open"
        val frame = frame(text, BarcodeFormat.QR_CODE)
        val encoded = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))
        assertEquals(encoded, scan(frame, Challenge.QR))
        assertEquals(encoded, ScanCode.camera(Challenge.QR, frame.rotate(), height, width, height))
        assertEquals(encoded, ScanCode.tag(text.toByteArray()))
        assertNull(ScanCode.tag(byteArrayOf()))
        assertNull(scan(frame, Challenge.BARCODE))
    }

    @Test fun productAndLabelCodesWorkInPortraitAndLandscapeWithoutSavingThePayload() {
        val formats = mapOf(
            BarcodeFormat.EAN_13 to "4006381333931",
            BarcodeFormat.EAN_8 to "96385074",
            BarcodeFormat.UPC_A to "036000291452",
            BarcodeFormat.UPC_E to "04252614",
            BarcodeFormat.CODE_128 to "Wake-Lake-27",
            BarcodeFormat.CODE_39 to "XP-SLEEP",
        )
        val seen = mutableSetOf<String>()
        for ((format, text) in formats) {
            // UPC-E has a six-module end guard. Leave at least nine quiet modules on each side.
            val data = frame(text, format, if (format == BarcodeFormat.UPC_E) 18 else null)
            val original = data.copyOf()
            val token = requireNotNull(scan(data, Challenge.BARCODE)) { format.name }
            assertEquals(44, token.length)
            assertEquals(ScanCode.tag("${format.name}:$text".toByteArray()), token)
            assertTrue(seen.add(token))
            assertFalse(token.contains(text))
            assertNull(scan(data, Challenge.QR))
            assertEquals(token, ScanCode.camera(Challenge.BARCODE, data.rotate(), height, width, height))
            assertArrayEquals(original, data)
            val alarm = Alarm(challenge = Challenge.BARCODE, token = token, checkMin = 5).checked()
            assertEquals(token, alarm.followUp(1234, true)?.token)
            assertEquals(token, alarm.followUp(1234, false)?.token)
            assertEquals(alarm, json.decodeFromString<Alarm>(json.encodeToString(alarm)).checked())
            assertEquals("", alarm.firstTask(Challenge.QR).token)
        }
    }

    @Test fun aPartlyClippedUpcLabelCannotFinishTheTask() {
        val narrow = frame("04252614", BarcodeFormat.UPC_E, 9)
        assertNull(scan(narrow, Challenge.BARCODE))
        assertNull(ScanCode.camera(Challenge.BARCODE, narrow.rotate(), height, width, height))
    }

    @Test fun typeAndContentMustMatchTheOriginalLabel() {
        val content = "5412345"
        val formats = listOf(BarcodeFormat.CODE_39, BarcodeFormat.CODE_128)
        val keys = formats.map { scan(frame(content, it), Challenge.BARCODE) }
        for (key in keys) {
            assertNotNull(key)
            assertNotEquals(scan(frame(content, BarcodeFormat.QR_CODE), Challenge.QR), key)
            assertNotEquals(scan(frame("5412355", BarcodeFormat.CODE_128), Challenge.BARCODE), key)
        }
        assertNotEquals(keys.first(), keys.last())
    }

    @Test fun unreadableFramesAndUnexpectedLayoutsNeverFinishTheTask() {
        val qr = frame("lake", BarcodeFormat.QR_CODE)
        for (type in listOf(Challenge.QR, Challenge.BARCODE)) {
            assertNull(ScanCode.camera(type, qr, width, height, width - 1))
            assertNull(ScanCode.camera(type, qr, width, 0, stride))
            assertNull(ScanCode.camera(type, qr, 0, height, stride))
            assertNull(ScanCode.camera(type, qr, width, height, Int.MAX_VALUE))
            assertNull(ScanCode.camera(type, qr, width, Int.MAX_VALUE, stride))
            assertNull(scan(qr.copyOf(qr.size - 1), type))
            assertNull(scan(ByteArray(qr.size), type))
        }
        for (type in Challenge.entries.filterNot { it.usesCamera }) assertNull(scan(qr, type))
    }
}
