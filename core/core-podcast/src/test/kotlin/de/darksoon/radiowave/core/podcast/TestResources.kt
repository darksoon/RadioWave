// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast

internal object TestResources {
    fun bytes(path: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { "Missing test resource $path" }
            .use { it.readBytes() }
}
