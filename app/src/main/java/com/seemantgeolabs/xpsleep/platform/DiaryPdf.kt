package com.seemantgeolabs.xpsleep.platform

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.seemantgeolabs.xpsleep.core.*
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A4 pages with vector lines and selectable text. The renderer only accepts a redacted snapshot. */
fun SleepDiary.writePdf(output: OutputStream) {
    val groups = pages
    val document = PdfDocument()
    // Android's native PDF writer can log and swallow a provider's IOException.
    // Render the bounded, text-only diary first and copy it from Kotlin.
    val rendered = ByteArrayOutputStream()
    try {
        groups.forEachIndexed { index, rows ->
            val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, index + 1).create())
            try {
                DiaryPage(page.canvas, this).draw(index + 1, groups.size, rows)
            } finally { document.finishPage(page) }
        }
        document.writeTo(rendered)
    } finally { document.close() }
    rendered.writeTo(output)
    output.flush()
}

private val fullDate = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
private val shortDate = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
private fun clock(minutes: Int) = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
private fun duration(minutes: Int) = String.format(Locale.ROOT, "%d h %02d min", minutes / 60, minutes % 60)

private class DiaryPage(private val canvas: Canvas, private val diary: SleepDiary) {
    private val ink = Color.rgb(20, 33, 56)
    private val muted = Color.rgb(72, 89, 113)
    private val teal = Color.rgb(0, 105, 95)
    private val line = Color.rgb(207, 217, 233)
    private val paper = Color.rgb(240, 244, 252)
    private val warning = Color.rgb(137, 81, 20)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(number: Int, total: Int, rows: List<DiaryRow>) {
        canvas.drawColor(Color.WHITE)
        text("XP-Sleep", 34, 38, 14, teal, bold = true)
        text("Sleep diary   /   $number of $total", 561, 38, 11, muted, right = true)
        text("${diary.start.format(fullDate)}  –  ${diary.until.format(fullDate)}", 34, 72, 23, bold = true)
        val day = diary.sleepDay
        val label = if (day.endDate) "end" else "start"
        val cutoff = if (day.cutoff == 0) "Wake dates" else "Days start at ${clock(day.cutoff)}, labeled by $label date"
        val scope = if (diary.filtered) "Matching days only" else "All qualifying days"
        text("$cutoff   ·   ${diary.recorded} recorded   ·   $scope", 34, 90, 10, muted)
        totals()
        header()
        rows.forEachIndexed { index, row -> entry(row, 202 + index * 34) }
        notes(minOf(694, 229 + rows.size * 34))
        rule(789)
        text("Personal estimates. Use professional advice for health concerns.", 34, 808, 10, muted)
        text("XP-Sleep", 561, 808, 10, teal, right = true, bold = true)
    }

    private fun totals() {
        paint.color = paper
        canvas.drawRoundRect(34f, 105f, 561f, 157f, 8f, 8f, paint)
        fun stat(x: Int, title: String, value: String) {
            text(title, x, 123, 10, muted)
            text(value, x, 144, 14, ink, bold = true)
        }
        stat(46, "Daily average", duration(diary.average))
        stat(177, "Sleep goal", duration(diary.goal))
        stat(307, "Goal reached", "${diary.met} of ${diary.recorded} days")
        stat(435, "Sleep debt", duration(diary.debt))
    }

    private fun header() {
        text("Date", 34, 181, 10, muted, bold = true)
        text("Total", 139, 181, 10, muted, right = true, bold = true)
        text("Naps", 171, 181, 10, muted, right = true, bold = true)
        text("Noon", 192, 181, 9, muted)
        text("00:00", 250, 181, 9, muted)
        text("Noon", 332, 181, 9, muted, right = true)
        text("Bed", 379, 181, 10, muted, right = true, bold = true)
        text("Wake", 426, 181, 10, muted, right = true, bold = true)
        text("Eff.", 472, 181, 10, muted, right = true, bold = true)
        text("Source", 561, 181, 10, muted, right = true, bold = true)
        rule(188)
    }

    private fun entry(row: DiaryRow, y: Int) {
        text(row.day.format(shortDate), 34, y, 10, ink, bold = true)
        if (row.minutes == null) {
            val note = when {
                row.overlap -> "Skipped: overlapping entries"
                diary.filtered -> "No matching data"
                else -> "No qualifying entry"
            }
            text(note, 192, y, 10, if (row.overlap) warning else muted)
        } else {
            val total = String.format(Locale.ROOT, "%dh %02dm", row.minutes / 60, row.minutes % 60)
            text(total, 139, y, 10, teal, right = true, bold = true)
            text(row.naps.toString(), 171, y, 10, right = true)
            timeline(row.spans, y)
            text(row.bed?.let(::clock) ?: "–", 379, y, 10, right = true)
            text(row.wake?.let(::clock) ?: "–", 426, y, 10, right = true)
            text(row.efficiency?.let { "$it%" } ?: "–", 472, y, 10, right = true)
            text(row.sourceLabel(), 561, y, 10, right = true)
            text(row.additional(), 34, y + 12, 9, muted)
        }
        rule(y + 20)
    }

    private fun timeline(spans: List<ClockSpan>, y: Int) {
        if (spans.isEmpty()) return
        val base = y.toFloat()
        paint.color = paper
        canvas.drawRect(192f, base - 8f, 332f, base + 1f, paint)
        paint.color = line
        canvas.drawRect(261.5f, base - 10f, 262.5f, base + 3f, paint)
        paint.color = teal
        fun edge(value: Long) = 192f + 140f * value / DAY
        for (span in spans) canvas.drawRect(edge(span.from), base - 7f, edge(span.until), base, paint)
    }

    private fun notes(top: Int) {
        text("Reading this diary", 34, top, 12, bold = true)
        val lines = listOf(
            "Daily totals include naps. Debt adds shortfalls from the goal on recorded days only.",
            "Bars show time in bed from noon to noon. Times use the local clock at the start of each recording.",
            "Bed, wake, efficiency (Eff.), source and optional readings describe the longest main sleep that day.",
            "Efficiency is sleep time divided by measured time in bed. Missing readings are left out.",
            "Excluded entries, pending timers, intervals under 1 minute and mostly unmeasured entries stay out.",
        )
        lines.forEachIndexed { index, item -> text(item, 34, top + 16 + index * 14, 10, muted) }
    }

    private fun rule(y: Int) {
        paint.color = line
        paint.strokeWidth = 0.7f
        canvas.drawLine(34f, y.toFloat(), 561f, y.toFloat(), paint)
    }

    private fun text(
        value: String, x: Int, y: Int, size: Int, color: Int = ink, right: Boolean = false, bold: Boolean = false,
    ) {
        paint.color = color
        paint.textSize = size.toFloat()
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        canvas.drawText(value, x.toFloat(), y.toFloat(), paint)
    }
}

private fun DiaryRow.sourceLabel() = when (main) {
    Source.TRACKED -> "Tracked"
    Source.MANUAL -> "Manual"
    Source.SLEEP_AS_ANDROID -> "Imported"
    Source.TIMER -> "Timer"
    null -> "Naps only"
}

private fun DiaryRow.additional() = buildList {
    unmeasuredSec?.takeIf { it > 0 }?.let { add("Unmeasured ${length(it)}") }
    rating?.let { add("Rating ${it.ratingText(Locale.ROOT)}/5") }
    readings?.let { r ->
        r.bpm?.let { add("Pulse $it bpm") }
        r.oxygen?.let { add("Oxygen $it%") }
        r.rmssd?.let { add("HRV $it ms") }
        r.breaths?.let { add("Breaths $it/min") }
        r.snoringSec?.let { add("Possible snoring ${length(it)}") }
    }
}.joinToString("    ·    ")

private fun length(seconds: Int) = if (seconds < 60) "$seconds s" else "${seconds / 60} min"
