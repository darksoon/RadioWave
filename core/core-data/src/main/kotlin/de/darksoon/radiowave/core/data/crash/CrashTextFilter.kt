// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

/**
 * For the texts Android itself adds to the end of a process (reason of an ANR, abort message of
 * native code); messages of exceptions have the stricter [KnownMessages].
 *
 * Takes everything out that could say what somebody listens to or where
 * they are: addresses, hosts, IPs, file paths, e-mail addresses, quoted text (station names,
 * search texts) and long codes. What helps to find the error stays: class names, Android's own
 * constants, method names and this app's services.
 *
 * When in doubt something is removed.
 */
internal object CrashTextFilter {
    const val MAX_INPUT = 2_000

    /** One line, whatever [text] looks like: a message must not be able to pose as a stack frame. */
    fun clean(text: String): String {
        val line = text.take(MAX_INPUT)
            .replace(CONTROL, " ")
            .replace(SPACES, " ")
            .trim()
            .replace(QUOTING_PARSER, "\$1 $TEXT")
            .replace(NESTED_MESSAGE, "\$1")
            .let(::withoutQuotes)
        return PATTERN.replace(line) { match ->
            val kind = REPLACEMENTS.indices.first { match.groups[it + 1] != null }
            when (val replacement = REPLACEMENTS[kind]) {
                KEPT -> match.value
                TEXT -> if (isSignature(match.value)) match.value else TEXT
                ID -> if (CAMEL_CASE.matches(match.value)) match.value else ID
                else -> replacement
            }
        }
    }

    /**
     * Quoted text can contain quotation marks itself, so pairs say nothing: everything from the
     * first to the last one goes, and to the end if there is only one. Only signatures stay.
     */
    private fun withoutQuotes(line: String): String {
        var text = line
        for ((opening, closing) in QUOTES) {
            var start = opening.find(text)?.range?.first
            while (start != null) {
                val signature = SIGNATURE.matchAt(text, start)?.takeIf { isSignature(it.value) } ?: break
                start = opening.find(text, signature.range.last + 1)?.range?.first
            }
            if (start == null) continue
            val end = closing.findAll(text).lastOrNull()?.range?.first?.takeIf { it > start } ?: text.lastIndex
            text = text.replaceRange(start, end + 1, TEXT)
        }
        return text
    }

    /** `'int java.lang.String.length()'`: this is how Android quotes methods and fields. */
    private fun isSignature(quoted: String): Boolean {
        val match = SIGNATURE.matchEntire(quoted) ?: return false
        val (type, parameters) = match.destructured
        // Without parameters it could also be "Radio name.domain": then the type has to be real.
        return parameters.isNotEmpty() || type.trimEnd('[', ']').let { it in PRIMITIVES || KEEP_ONLY.matches(it) }
    }

    private const val KEPT = ""
    private const val TEXT = "<text>"
    private const val ID = "<id>"

    private val CONTROL = Regex("[\\p{Cc}\\p{Cf}\\u2028\\u2029]+")
    private val SPACES = Regex(" {2,}")

    /** These parsers repeat a piece of what they read, starting anywhere in it. */
    private val QUOTING_PARSER = Regex("(JSON input:|\\(?position:).*", RegexOption.IGNORE_CASE)

    /** `x.y.SomeException: message` inside another text: the message can be anything. */
    private val NESTED_MESSAGE = Regex("((?:[\\w\$]+\\.)+[\\w\$]*(?:Exception|Error)): .*")
    private val QUOTES = listOf(
        "\"" to "\"",
        "(?<![\\p{L}\\p{N}])'" to "'",
        "`" to "`",
        "[\\u201C\\u201E\\u00AB\\u2018\\u201A]" to "[\\u201C\\u201D\\u00BB\\u2018\\u2019]",
    ).map { (opening, closing) -> Regex(opening) to Regex(closing) }
    private val PRIMITIVES = setOf("void", "boolean", "byte", "char", "short", "int", "long", "float", "double")
    private val SIGNATURE =
        Regex("'(?:static )?([\\w.\$\\[\\]]+) [\\w.\$]+\\.[\\w\$<>]+(\\([\\w.\$\\[\\], ]*\\))?'")

    /** `ForegroundServiceDidNotStartInTimeException` is long, but a word and not a code. */
    private val CAMEL_CASE = Regex("[A-Za-z][a-z]+(?:[A-Z][a-z]+){2,}")

    private const val QUOTED =
        "\"[^\"]*(?:\"|\$)|(?<![\\p{L}\\p{N}])'[^']*(?:'|\$)|`[^`]*(?:`|\$)" +
            "|[\\u201C\\u201E][^\\u201C\\u201D]*(?:[\\u201C\\u201D]|\$)|\\u00AB[^\\u00BB]*(?:\\u00BB|\$)" +
            "|[\\u2018\\u201A][^\\u2018\\u2019]*(?:[\\u2018\\u2019]|\$)"

    /** This app's components, class names of known packages, `Service.startForeground()`. */
    private const val KEEP =
        "de\\.darksoon\\.radiowave(?![\\w-])(?:/[\\w.\$]*(?![\\w/-]))?(?:\\.[A-Za-z_\$][\\w\$]*)*" +
            "|(?:java|javax|kotlin|kotlinx|android|androidx|dagger|okhttp3|okio|coil3|retrofit2" +
            "|com\\.android|com\\.google\\.(?:android|common))" +
            "(?:\\.[a-z][\\w\$]*)*\\.[A-Z][\\w\$]*(?:\\.[A-Za-z_][\\w\$]*)*(?![\\w/-]|\\.\\w)" +
            "|[A-Z][A-Za-z]+\\.[a-z][A-Za-z]+\\(\\)"
    private const val URL =
        "[A-Za-z][A-Za-z0-9+.-]*:/{1,3}[^\\s\"'<>]+|(?:data|mailto|tel|geo|content|sms):[^\\s\"'<>]+"
    private const val EMAIL = "[^\\s\"'<>()@,;:=/]+@[\\p{L}\\p{N}-]+(?:\\.[\\p{L}\\p{N}-]+)+"
    private const val IP_V4 = "/?\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d{1,5})?(?:/[^\\s\"'<>)]*)?"
    private const val IP_V6 =
        "/?\\[?(?:[0-9A-Fa-f]{0,4}:){2,7}(?:\\d{1,3}(?:\\.\\d{1,3}){3}|[0-9A-Fa-f]{0,4})(?:%\\w+)?\\]?(?::\\d{1,5})?"
    private const val HOST =
        "[\\p{L}\\p{N}_-]+(?:\\.[\\p{L}\\p{N}_-]+)*\\.(?:[xX][nN]--[A-Za-z0-9-]+|\\p{L}{2,})" +
            "(?::\\d{1,5})?(?:[/?][^\\s\"'<>)]*)?|localhost(?::\\d{1,5})?"

    /** File names contain spaces: a path into the storage goes up to `: ` or ` (`, or to the end. */
    private const val PATH =
        "/(?:data|storage|sdcard|mnt|system|vendor|apex|product|proc)/" +
            "(?:[^\"]*?(?=: )|[^\"]*?(?= \\()|[^\"]*)" +
            "|/[^\\s\"'<>()\\[\\],;:]+"
    private const val LONG = "[\\p{L}\\p{N}_+=%~-]{24,}|\\d{9,}"

    private val KEEP_ONLY = Regex(KEEP)

    private val REPLACEMENTS = listOf(TEXT, KEPT, "<url>", "<email>", "<ip>", "<path>", "<host>", ID)

    /** One group per entry of [REPLACEMENTS]; the first that fits at the leftmost place wins. */
    private val PATTERN = Regex(
        listOf(
            QUOTED,
            "(?<![\\w.-])(?:$KEEP)",
            URL,
            EMAIL,
            "(?<![\\p{L}\\p{N}.:])(?:$IP_V4|$IP_V6)(?![\\p{L}\\p{N}])",
            PATH,
            HOST,
            LONG,
        ).joinToString("|") { "($it)" },
    )
}
