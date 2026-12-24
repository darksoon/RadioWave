// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

/**
 * Which part of an exception's message may stand in a report. A message can quote anything, also
 * a station name or a search text, and no filter recognizes every one of them. So only messages
 * known from Android, the Java runtime and the libraries get in, and of those only the part a
 * pattern describes: fixed words, class and method names, numbers. Of all others only the class
 * remains, which together with the stack is mostly enough.
 */
internal object KnownMessages {
    private const val NAME = "[\\w\$]+(?:\\.[\\w\$]+)+"
    private const val COMPONENT = "[\\w.\$]+(?:/[\\w.\$]+)?"

    private val PATTERNS = listOf(
        // The unkept promise of a foreground service, and what else Android says about services.
        "Context\\.startForegroundService\\(\\) did not then call Service\\.startForeground\\(\\)" +
            "(?:: ServiceRecord\\{[0-9a-f]+ u\\d+ $COMPONENT(?: [a-z]+:[\\w.:]+)*\\})?",
        "Last startServiceCommon\\(\\) call for this service was made here",
        "(?:startForegroundService\\(\\)|Service\\.startForeground\\(\\)) not allowed due to " +
            "mAllowStartForeground false(?:: service $COMPONENT)?",
        "Not allowed to start service Intent \\{(?: (?:act|flg|cmp|pkg)=$COMPONENT)*",
        "Starting FGS with(?:out a)? type(?: \\w+)?",
        "Time limit(?: already)? exhausted for foreground service type \\w+",
        "A foreground service of type \\w+ did not stop within its timeout(?:: $COMPONENT)?",
        "Bad notification(?: for startForeground)?(?:: $NAME: invalid channel for service notification)?",
        "Unable to (?:create|start|stop|resume|pause|destroy|instantiate|get|make|bind to|unbind to) " +
            "(?:application|activity|service|receiver|provider) (?:ComponentInfo\\{$COMPONENT\\}|$NAME)",
        "shell-induced crash",
        // Runtime
        "Attempt to [a-z ]+'[\\w.\$\\[\\]<>, ()-]+' on a null object reference",
        "Attempt to [a-z ]+ null array",
        "Parameter specified as non-null is null: method $NAME, parameter \\w+",
        "null cannot be cast to non-null type $NAME",
        "(?:class )?$NAME cannot be cast to (?:class )?$NAME",
        "lateinit property \\w+ has not been initialized",
        "(?:Index:? |index[=:]? ?)-?\\d+(?: out of bounds for length |, Size: |, size: |, length: )\\d+",
        "length=\\d+; index=-?\\d+",
        "begin -?\\d+, end -?\\d+, length \\d+",
        "Failed to allocate a \\d+ byte allocation with \\d+ free bytes and \\w+ until OOM",
        "pthread_create \\(\\w+ stack\\) failed: [A-Za-z ]+",
        "stack size \\w+",
        "data parcel size \\d+ bytes",
        // Android and libraries
        "Only the original thread that created a view hierarchy can touch its views",
        "Can not perform this action after onSaveInstanceState",
        "Can't create handler inside thread",
        "Unable to add window",
        "Player is accessed on the wrong thread",
        "Vertically scrollable component was measured with an infinity maximum height constraints",
        "LayoutNode should be attached to an owner",
        "Cannot access database on the main thread",
        "Room cannot verify the data integrity",
        "A migration from \\d+ to \\d+ was required but not found",
        "(?:database is locked|database disk image is malformed|database or disk is full|disk I/O error" +
            "|unable to open database file|unknown error)(?: \\(code \\d+(?: \\w+)?)?",
        "(?:UNIQUE|FOREIGN KEY|NOT NULL) constraint failed",
        "Neither user \\d+ nor current process has $NAME",
    ).map { Regex(it) }

    /** Null: not known, or there is none. */
    fun excerpt(message: String?): String? {
        val text = message?.trimStart() ?: return null
        return PATTERNS.firstNotNullOfOrNull { it.matchAt(text, 0)?.value }
    }
}
