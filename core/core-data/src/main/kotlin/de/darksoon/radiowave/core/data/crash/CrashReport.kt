// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Device and app, the same for every report of this installation. */
internal data class CrashEnvironment(
    /** `play` or `github`: which build it is, and with that which mapping file reads the trace. */
    val edition: String,
    val androidVersion: String,
    val androidApi: Int,
    val manufacturer: String,
    val model: String,
)

/**
 * One stored report. [json] is all there is to it: what the user reads under "View report" is
 * this text, and exactly this text is sent. The field names are written out (no generated
 * serializers), so R8 cannot touch them; the server refuses any other field.
 */
internal data class CrashReport(val json: JsonObject) {
    val id: String get() = json.getValue(ID).jsonPrimitive.content

    /** Pretty-printed, with the user's own words added if there are any. */
    fun text(comment: String = ""): String {
        val words = tidyComment(comment)
        val full = if (words.isEmpty()) json else JsonObject(json + (COMMENT to JsonPrimitive(words)))
        return FORMAT.encodeToString(JsonObject.serializer(), full)
    }

    companion object {
        const val SCHEMA = 1
        const val MAX_COMMENT = 500
        const val MAX_BYTES = 64 * 1024

        // Room for the other fields and the comment, whatever characters it is made of.
        private const val MAX_TRACE_BYTES = 44 * 1024
        private const val MAX_TRACE_LINES = 400
        private const val MAX_LINE = 400
        private const val MAX_WORD = 60
        private const val MAX_STEP_AGE_S = 999_999L

        private const val ID = "id"
        private const val COMMENT = "comment"
        private val FORMAT = Json { prettyPrint = true }

        fun parse(text: String): CrashReport? = runCatching {
            CrashReport(FORMAT.parseToJsonElement(text).jsonObject).also {
                require(it.json.getValue("schema").jsonPrimitive.long == SCHEMA.toLong())
                UUID.fromString(it.id)
            }
        }.getOrNull()

        fun create(
            environment: CrashEnvironment,
            kind: CrashKind,
            versionName: String,
            versionCode: Long,
            wallMs: Long,
            playing: Boolean,
            foreground: Boolean,
            trace: List<String>,
            steps: List<String>,
            id: String = UUID.randomUUID().toString(),
        ) = CrashReport(
            buildJsonObject {
                put("schema", SCHEMA)
                put(ID, id)
                put("versionName", word(versionName))
                put("versionCode", versionCode)
                put("edition", environment.edition)
                put("android", word(environment.androidVersion))
                put("api", environment.androidApi)
                put("manufacturer", word(environment.manufacturer))
                put("model", word(environment.model))
                put("kind", kind.id)
                // Only the hour: the exact time would say more about the user than about the error.
                put("hour", Instant.ofEpochMilli(wallMs).truncatedTo(ChronoUnit.HOURS).toString())
                put("playing", playing)
                put("foreground", foreground)
                putJsonArray("trace") { limit(trace).forEach { add(it) } }
                putJsonArray("steps") { steps.takeLast(CrashDump.MAX_STEPS).forEach { add(it) } }
            },
        )

        /** The exception with its causes, in the form `retrace` understands; see [KnownMessages]. */
        fun traceOf(errors: List<CrashDump.Error>): List<String> = errors.flatMapIndexed { index, error ->
            val message = KnownMessages.excerpt(error.message)
            val head = (if (index == 0) "" else "Caused by: ") + error.className +
                if (message != null) ": $message" else ""
            buildList {
                add(head)
                error.frames.forEach { add("    at $it") }
                if (error.omittedFrames > 0) add("    ... ${error.omittedFrames} more")
            }
        }

        /** `-12s PLAY`: seconds before the end of the process, which was at [endElapsedMs]. */
        fun stepsOf(steps: List<CrashDump.Step>, endElapsedMs: Long): List<String> = steps.map { step ->
            val seconds = ((endElapsedMs - step.elapsedMs) / 1_000L).coerceIn(0L, MAX_STEP_AGE_S)
            "-${seconds}s ${step.id}"
        }

        /**
         * [stepsOf] for the running process together with earlier ones, whose uptime may count
         * from another start of the phone.
         */
        fun stepsOfAll(dumps: List<CrashDump>, nowMs: Long): List<String> = stepsOf(
            dumps.flatMap { dump ->
                val bootMs = dump.wallMs - dump.elapsedMs
                dump.steps.map { it.copy(elapsedMs = it.elapsedMs + bootMs) }
            }.filter { nowMs - it.elapsedMs < PROBLEM_WINDOW_MS }.sortedBy { it.elapsedMs },
            endElapsedMs = nowMs,
        )

        fun tidyComment(comment: String): String = comment
            .replace(NOT_IN_A_COMMENT, " ")
            .trim()
            .take(MAX_COMMENT)

        private fun limit(trace: List<String>): List<String> {
            var bytes = 0
            return trace.take(MAX_TRACE_LINES)
                .map { line -> line.replace(CONTROL, " ").take(MAX_LINE) }
                // Quotes and backslashes are doubled in JSON; the rest is indentation.
                .takeWhile { line ->
                    bytes += line.encodeToByteArray().size + line.count { it == '"' || it == '\\' } + LINE_OVERHEAD
                    bytes <= MAX_TRACE_BYTES
                }
        }

        private fun word(text: String): String =
            text.replace(CONTROL, " ").trim().take(MAX_WORD).ifEmpty { "?" }

        private const val PROBLEM_WINDOW_MS = 2L * 24 * 60 * 60_000
        private const val LINE_OVERHEAD = 12
        private val CONTROL = Regex("\\p{Cc}")
        private val NOT_IN_A_COMMENT = Regex("[\\p{Cc}&&[^\\n]]")
    }
}
