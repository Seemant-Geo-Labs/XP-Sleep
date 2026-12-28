package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.*
import kotlin.random.Random

/** Original vector scene, composed in a 380 × 246 coordinate space. */
@Composable
fun Horizon(modifier: Modifier, progress: Float? = null) {
    Canvas(modifier) {
        val sx = size.width / 380f
        val sy = size.height / 246f
        withTransform({ scale(sx, sy, Offset.Zero) }) {
            sky()
            val x = if (progress == null) 292f else 235f + 102f * progress.coerceIn(0f, 1f)
            val y = 79f - 23f * sin(((x - 235) / 102) * PI.toFloat())
            val center = Offset(x, y)
            withTransform({ scale(sy / sx, 1f, center) }) { moon(center) }
            peaks()
            lake(x)
            shores()
        }
    }
}

private fun DrawScope.sky() {
    val sky = Brush.verticalGradient(
        0f to Color(0xFF142746), 0.34f to Color(0xFF2A4974), 0.62f to Color(0xFF657AAA),
        0.89f to Color(0xFFDB9F9A), 1f to Color(0xFFFFCC9B), startY = 0f, endY = 188f,
    )
    drawRect(sky, size = Size(380f, 190f))
    drawRect(Brush.horizontalGradient(listOf(Color(0x88203257), Color.Transparent), endX = 295f), size = Size(380f, 175f))
    val random = Random(84)
    repeat(68) {
        val x = random.nextFloat() * 380
        val y = random.nextFloat() * 120
        if (x > 202 || y < 18 || y > 110) {
            val r = random.nextFloat() * 0.82f + 0.3f
            drawCircle(Color.White.copy(alpha = 0.25f + random.nextFloat() * 0.64f), r, Offset(x, y))
        }
    }
    for ((x, y) in listOf(229f to 48f, 331f to 88f, 153f to 18f, 364f to 28f, 202f to 94f)) {
        drawPath(Path().apply {
            moveTo(x, y - 3.8f); quadraticTo(x, y, x + 2.8f, y); quadraticTo(x, y, x, y + 3.8f)
            quadraticTo(x, y, x - 2.8f, y); quadraticTo(x, y, x, y - 3.8f)
        }, Color(0xFFFFE4BE))
    }
    val wisp = Color(0x36FFD5B4)
    drawPath(Path().apply {
        moveTo(380f, 101f); lineTo(360f, 101f); quadraticTo(336f, 92f, 321f, 103f)
        lineTo(287f, 108f); lineTo(380f, 106f)
        moveTo(147f, 119f); lineTo(167f, 116f); quadraticTo(184f, 108f, 198f, 115f)
        lineTo(231f, 118f)
    }, wisp)
}

private fun DrawScope.moon(center: Offset) {
    drawCircle(Brush.radialGradient(listOf(Color(0x32FFE4A9), Color.Transparent), center, 60f), 60f, center)
    drawCircle(Color(0x33FFE9C9), 25f, center)
    drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFF2D7), Color(0xFFFFCC99)),
        center.y - 21f, center.y + 21f), 21f, center)
    val color = Color(0x22CD8C63)
    drawCircle(color, 4.6f, center + Offset(-9f, 4f))
    drawCircle(color, 2.8f, center + Offset(-3f, 12f))
    drawCircle(color, 1.8f, center + Offset(11f, -7f))
}

private fun DrawScope.peaks() {
    drawPath(Path().apply {
        moveTo(0f, 108f); lineTo(52f, 128f); lineTo(71f, 122f); lineTo(112f, 144f)
        lineTo(126f, 138f); lineTo(147f, 148f); lineTo(167f, 142f); lineTo(185f, 148f)
        lineTo(209f, 133f); lineTo(218f, 138f); lineTo(250f, 110f); lineTo(262f, 123f)
        lineTo(270f, 125f); lineTo(291f, 145f); lineTo(311f, 138f); lineTo(380f, 113f)
        lineTo(380f, 190f); lineTo(0f, 190f)
    }, Color(0xFF6976A1))
    drawPath(Path().apply {
        moveTo(225f, 132f); lineTo(250f, 110f); lineTo(262f, 123f); lineTo(270f, 125f)
        lineTo(280f, 135f); lineTo(256f, 122f); lineTo(252f, 125f)
        lineTo(250f, 117f); lineTo(241f, 125f); lineTo(243f, 121f)
    }, Color(0xFFFFCFAE))
    drawPath(Path().apply {
        moveTo(0f, 99f); lineTo(36f, 128f); lineTo(45f, 126f); lineTo(63f, 139f)
        lineTo(84f, 143f); lineTo(101f, 154f); lineTo(146f, 160f)
        lineTo(168f, 151f); lineTo(189f, 140f); lineTo(204f, 146f); lineTo(221f, 153f)
        lineTo(260f, 137f); lineTo(282f, 150f); lineTo(325f, 115f)
        lineTo(333f, 119f); lineTo(352f, 104f); lineTo(380f, 125f)
        lineTo(380f, 192f); lineTo(0f, 192f)
    }, Color(0xFF425A86))
    drawPath(Path().apply {
        moveTo(0f, 128f); cubicTo(45f, 138f, 112f, 174f, 188f, 169f)
        cubicTo(249f, 161f, 281f, 174f, 380f, 124f)
        lineTo(380f, 191f); lineTo(0f, 191f)
    }, Color(0xFF2C476E))
    val random = Random(326)
    for (i in 0..88) {
        val x = i * 4.4f
        val y = 183 - (x - 205).pow(2) * 0.00098f
        fir(x, y, random.nextFloat() * 11 + 5, Color(0xFF233D61))
    }
}

private fun DrawScope.lake(moon: Float) {
    drawRect(Brush.verticalGradient(listOf(Color(0xFF708AB3), Color(0xFF334E7A), Color(0xFF1C375F)),
        startY = 181f, endY = 246f), Offset(0f, 181f), Size(380f, 65f))
    val random = Random(34)
    repeat(46) {
        val x = random.nextFloat() * 380
        val y = random.nextFloat() * 60 + 182
        drawLine(Color(0x338FBDDE), Offset(x, y), Offset(x + random.nextFloat() * 36 + 4, y), 0.8f)
    }
    repeat(22) {
        val y = 182f + it * 2.8f
        val x = moon - it * 1.9f + random.nextFloat() * 18 - 9
        val w = 12 + random.nextFloat() * (it + 6)
        drawLine(Color(0xFFFFDDAB).copy(alpha = 0.8f - it * 0.03f),
            Offset(x - w / 2, y), Offset(x + w / 2, y), 1.3f, StrokeCap.Round)
    }
}

private fun DrawScope.fir(x: Float, y: Float, h: Float, color: Color) {
    val p = Path()
    for (j in 0..3) {
        val tip = y - h * (1f - j * 0.18f)
        val w = (0.07f + j * 0.033f) * h
        p.moveTo(x, tip); p.lineTo(x - w, tip + h * 0.38f)
        p.lineTo(x, tip + h * 0.33f); p.lineTo(x + w, tip + h * 0.38f); p.close()
    }
    drawPath(p, color)
    drawLine(color, Offset(x, y), Offset(x, y - h * 0.23f), h * 0.035f)
}

private fun DrawScope.shores() {
    val pine = Color(0xFF142D4D)
    val near = Color(0xFF0F233F)
    val random = Random(189)
    drawPath(Path().apply {
        moveTo(0f, 156f); quadraticTo(94f, 178f, 197f, 186f)
        quadraticTo(99f, 196f, 0f, 188f)
        moveTo(380f, 150f); quadraticTo(306f, 176f, 237f, 183f)
        lineTo(380f, 189f)
    }, pine)
    repeat(29) {
        val x = it * 5.8f
        if (x < 77 || x > 123) fir(x, 167 + x * 0.12f, (1 - x / 184) * (random.nextFloat() * 33 + 13), pine)
    }
    for (i in 0..18) {
        val x = 270 + i * 6.4f
        fir(x, 186f - i * 0.98f, (i + 3) * (0.7f + random.nextFloat()), pine)
    }
    drawRect(near, Offset(81f, 166f), Size(35f, 15f))
    drawPath(Path().apply {
        moveTo(77f, 168f); lineTo(88f, 156f); lineTo(109f, 156f); lineTo(120f, 168f)
    }, near)
    drawLine(Color(0xFFB1CBDE), Offset(77f, 168f), Offset(88f, 156f), 1.5f)
    drawLine(Color(0xFF8CA5C9), Offset(88f, 156f), Offset(109f, 156f), 1.5f)
    drawRect(near, Offset(103f, 151f), Size(4f, 8f))
    for (x in listOf(85f, 90f, 105f, 110f)) drawRect(Color(0xFFFFCE85), Offset(x, 170f), Size(3.6f, 6f))
    drawPath(Path().apply {
        moveTo(0f, 171f); cubicTo(23f, 204f, 97f, 184f, 148f, 206f)
        lineTo(65f, 213f); lineTo(89f, 219f); lineTo(51f, 222f)
        lineTo(129f, 234f); lineTo(177f, 246f); lineTo(0f, 246f)
        moveTo(380f, 177f); quadraticTo(353f, 197f, 308f, 205f)
        lineTo(355f, 209f); lineTo(307f, 220f); lineTo(326f, 222f)
        lineTo(233f, 246f); lineTo(380f, 246f)
    }, near)
    for ((x, h) in listOf(7f to 95f, 22f to 70f, 37f to 52f, 48f to 78f, 62f to 31f, 74f to 18f)) fir(x, 203f, h, near)
    for ((x, h) in listOf(373f to 104f, 353f to 76f, 343f to 39f, 328f to 53f, 315f to 25f))
        fir(x, 205f, h, near)
}
