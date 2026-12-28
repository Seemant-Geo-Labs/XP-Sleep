package com.seemantgeolabs.xpsleep.core

import java.io.OutputStream
import java.time.format.DateTimeFormatter

/** An analysis table for one night. Every cell comes from a typed value, never from free text. */
internal class TimelineCsv(private val clock: Boolean, private val events: Boolean) {
    private enum class Kind { INTERVAL, GAP, IMPORTED_STAGE, EVENT }

    private data class Row(
        val kind: Kind, val at: Long, val duration: Long = 0, val sample: Sample? = null,
        val event: Event? = null, val stage: ImportedStage? = null,
    )

    fun write(session: Session, output: OutputStream) {
        val night = session.checked().night
        val rows = rows(session)
        require(rows.isNotEmpty()) { "Choose event types to export this entry." }
        val writer = output.bufferedWriter(Charsets.UTF_8)
        writer.write("xp_timeline_version,kind,source,offset_ms,duration_ms,local_start,activity,original_activity," +
            "awake_cause,sparse_signals,motion,sonar,noise_dbfs,light_lux,heart_bpm,hrv_rmssd_ms,oxygen_percent," +
            "breaths_per_minute,snore_seconds,imported_motion,imported_noise,imported_stage,event_type," +
            "confidence_percent,snooze_minutes,battery_percent,charging\r\n")
        for (row in rows) {
            writer.write(fields(row, night).joinToString(","))
            writer.write("\r\n")
        }
        writer.flush()
    }

    /** A gap denotes missing measurement intervals. Timers and event-only imports have no interval stream. */
    private fun rows(session: Session): List<Row> = buildList {
        val n = session.night
        var cursor = n.start
        for (sample in session.samples) {
            if (sample.at > cursor) add(Row(Kind.GAP, cursor, sample.at - cursor))
            cursor = minOf(n.end, sample.at + sample.seconds * 1000L)
            add(Row(Kind.INTERVAL, sample.at, cursor - sample.at, sample))
        }
        if (session.samples.isNotEmpty() && cursor < n.end) add(Row(Kind.GAP, cursor, n.end - cursor))
        if (n.source == Source.SLEEP_AS_ANDROID) {
            for (stage in session.events.importedStages()) {
                add(Row(Kind.IMPORTED_STAGE, stage.start, stage.end - stage.start, stage = stage.stage))
            }
        }
        if (events) for (event in session.events) add(Row(Kind.EVENT, event.at, event = event))
        sortBy { it.at }
    }

    private fun fields(row: Row, n: Night): List<String> {
        val time = if (clock) DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(row.at.local(n.zoneId)) else ""
        val imported = if (n.source == Source.SLEEP_AS_ANDROID) row.event?.observation() else null
        return listOf("1", row.kind.name, n.source.name, (row.at - n.start).toString(), row.duration.toString(), time) +
            phases(row.sample) + readings(row.sample, imported) + eventFields(row)
    }

    private fun phases(sample: Sample?): List<String> {
        val cause = sample?.awakeCause?.takeIf { events || !it.isMarker }
        val sparse = sample?.sparse.orEmpty().map { it.name }.sorted().joinToString("|")
        return listOf(sample?.phase?.name.orEmpty(), sample?.estimatedPhase?.name.orEmpty(), cause?.name.orEmpty(), sparse)
    }

    private fun eventFields(row: Row): List<String> {
        val event = row.event
        return listOf(
            row.stage?.name.orEmpty(), event?.type?.name.orEmpty(), event?.confidence.cell(),
            event?.wake?.snoozeMin.cell(), event?.battery?.percent.cell(), event?.battery?.charging?.toString().orEmpty(),
        )
    }

    private fun readings(s: Sample?, observation: Observation?): List<String> {
        fun imported(vital: Vital) = observation?.takeIf { it.type == vital }?.value
        return listOf(s?.movement, s?.echo, s?.db, s?.lux, s?.bpm ?: imported(Vital.HR), s?.rmssd,
            s?.oxygen ?: imported(Vital.SPO2), s?.breaths ?: imported(Vital.RR), s?.takeIf { it.snoreMeasured }?.snoreSec,
            s?.importedMotion, s?.importedNoise).map { it.cell() }
    }

    private fun Number?.cell() = this?.toString().orEmpty()
}
