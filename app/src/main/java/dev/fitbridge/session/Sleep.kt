package dev.fitbridge.session

/**
 * Sleep summary (health data types 16 and 17).
 *
 * Type 16 carries sleep episodes: a start (field 1), an end (field 2) and a
 * score (field 83, one byte) as id-prefixed fields inside length-prefixed
 * records. Type 17 carries the stage breakdown: eight fields per record,
 * `1` start, `2` end, `82` stage, `85` sleep id (16 bytes), with the stage
 * values below.
 */
object Sleep {

    const val AWAKE = 40001
    const val LIGHT = 40002
    const val DEEP = 40003
    const val REM = 40004

    /** One sleep episode, in epoch milliseconds. */
    data class Episode(val id: String, val start: Long, val end: Long)

    /** One stage row of an episode, in epoch milliseconds. */
    data class Stage(val sleepId: String, val start: Long, val end: Long, val kind: Int)

    /** Decoded sleep of one packet: episodes plus their stage rows. */
    data class Summary(
        val episodes: List<Episode>,
        val stages: List<Stage>,
        val totalMinutes: Int,
        val stageMinutes: Map<Int, Int>,
    )

    private const val HEADER = 6
    private val TIMESTAMP_IDS = setOf(1, 2, 3, 5, 151, 153)
    private const val SCORE_ID = 83

    /** Stage field ids in type-17 records. */
    private const val STAGE_START = 1
    private const val STAGE_END = 2
    private const val STAGE_KIND = 82
    private const val STAGE_SLEEP_ID = 85
    private val STAGE_TIMESTAMP_IDS = setOf(1, 2, 3, 5, 82, 151, 153)
    private const val SLEEP_ID_SIZE = 16

    /** Human name of a stage value, for the UI. */
    fun stageName(kind: Int): String = when (kind) {
        AWAKE -> "Бодрствование"
        LIGHT -> "Лёгкий"
        DEEP -> "Глубокий"
        REM -> "REM"
        else -> "Стадия $kind"
    }

    /** Total sleep minutes across the records of one packet. */
    fun parseMinutes(packet: ByteArray): Int? {
        if (HealthPackets.typeOf(packet) != HealthPackets.TYPE_SLEEP) return null
        val spans = episodeSpans(packet)
        return if (spans.isEmpty()) null else spans.sumOf { ((it.second - it.first) / 60_000).toInt() }
    }

    /**
     * Decodes episodes (type 16) and stages (type 17) of one packet, merges
     * adjacent rows and totals the minutes per stage.
     */
    fun parse(packet: ByteArray): Summary? = when (HealthPackets.typeOf(packet)) {
        HealthPackets.TYPE_SLEEP -> {
            val episodes = episodeSpans(packet).mapIndexed { index, (start, end) ->
                Episode("$start:$end:$index", start, end)
            }
            if (episodes.isEmpty()) null else {
                Summary(episodes, emptyList(), minutes(episodes), emptyMap())
            }
        }
        HealthPackets.TYPE_SLEEP_STAGE -> {
            val stages = mergeStages(parseStages(packet))
            if (stages.isEmpty()) null else {
                Summary(
                    emptyList(),
                    stages,
                    // Total sleep excludes the awake rows.
                    minutesOf(stages.filter { it.kind != AWAKE }),
                    stageMinutes(stages),
                )
            }
        }
        else -> null
    }

    /** Parses the type-17 stage rows, skipping malformed records. */
    fun parseStages(packet: ByteArray): List<Stage> {
        if (HealthPackets.typeOf(packet) != HealthPackets.TYPE_SLEEP_STAGE) return emptyList()
        val out = mutableListOf<Stage>()
        var offset = HEADER
        while (offset < packet.size) {
            val continuation = packet[offset].toInt() and 0xFF
            if (continuation != 0 && continuation != 1) break
            offset++
            if (offset + 8 > packet.size) break
            var start: Long? = null
            var end: Long? = null
            var kind: Int? = null
            var sleepId: String? = null
            var valid = true
            repeat(8) {
                if (!valid || offset >= packet.size) { valid = false; return@repeat }
                val id = packet[offset].toInt() and 0xFF
                offset++
                val size = when (id) {
                    in STAGE_TIMESTAMP_IDS -> 4
                    STAGE_SLEEP_ID -> SLEEP_ID_SIZE
                    else -> -1
                }
                if (size < 0 || offset + size > packet.size) { valid = false; return@repeat }
                when (id) {
                    STAGE_START -> if (start == null) start = HealthPackets.timestampMillis(le32(packet, offset))
                    STAGE_END -> if (end == null) end = HealthPackets.timestampMillis(le32(packet, offset))
                    STAGE_KIND -> if (kind == null) kind = le32(packet, offset)
                    STAGE_SLEEP_ID -> if (sleepId == null) {
                        sleepId = packet.copyOfRange(offset, offset + size)
                            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                    }
                }
                offset += size
            }
            if (!valid) break // a malformed record leaves the stream unaligned
            if (valid) {
                val s = start
                val e = end
                val k = kind
                val sid = sleepId
                if (s != null && e != null && k != null && sid != null && e > s) {
                    out += Stage(sid, s, e, k)
                }
            }
            if (continuation == 0) break
        }
        return out
    }

    /** Sorts by start and joins rows of the same stage that touch. */
    fun mergeStages(stages: List<Stage>): List<Stage> {
        val merged = mutableListOf<Stage>()
        stages.sortedWith(compareBy({ it.sleepId }, { it.start })).forEach { stage ->
            val last = merged.lastOrNull()
            if (last != null && last.sleepId == stage.sleepId && last.kind == stage.kind &&
                stage.start <= last.end
            ) {
                if (stage.end > last.end) merged[merged.lastIndex] = last.copy(end = stage.end)
            } else {
                merged += stage
            }
        }
        return merged.sortedBy { it.start }
    }

    /** Minutes per stage value. */
    fun stageMinutes(stages: List<Stage>): Map<Int, Int> =
        stages.groupBy { it.kind }.mapValues { (_, rows) -> minutesOf(rows) }

    private fun minutesOf(rows: List<Stage>): Int =
        (rows.sumOf { it.end - it.start } / 60_000).toInt()

    private fun minutes(episodes: List<Episode>): Int =
        (episodes.sumOf { it.end - it.start } / 60_000).toInt()

    /** Start/end pairs of the type-16 records, skipping malformed ones. */
    private fun episodeSpans(packet: ByteArray): List<Pair<Long, Long>> {
        val spans = mutableListOf<Pair<Long, Long>>()
        var offset = HEADER
        while (offset < packet.size) {
            val continuation = packet[offset].toInt()
            if (continuation != 0 && continuation != 1) break
            offset++
            if (offset + 4 > packet.size) break
            val length = le32(packet, offset)
            offset += 4
            if (length <= 0 || offset + length > packet.size) break
            val record = packet.copyOfRange(offset, offset + length)
            offset += length
            span(record)?.let { spans += it }
            if (continuation == 0) break
        }
        return spans
    }

    /** Start and end of a record, if both exist and the end is after the start. */
    private fun span(record: ByteArray): Pair<Long, Long>? {
        var start: Long? = null
        var end: Long? = null
        var i = 0
        while (i < record.size) {
            val id = record[i].toInt() and 0xFF
            i++
            val size = when (id) {
                in TIMESTAMP_IDS -> 4
                SCORE_ID -> 1
                else -> return null
            }
            if (i + size > record.size) return null
            if (id == 1 && start == null) start = HealthPackets.timestampMillis(le32(record, i))
            if (id == 2 && end == null) end = HealthPackets.timestampMillis(le32(record, i))
            i += size
        }
        val s = start ?: return null
        val e = end ?: return null
        if (e <= s) return null
        return s to e
    }

    private fun le32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
