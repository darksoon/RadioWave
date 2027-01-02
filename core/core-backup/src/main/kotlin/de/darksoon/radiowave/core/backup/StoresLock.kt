// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import kotlinx.coroutines.sync.Mutex

/** A restore changes one store after the other. The sync must see none of the states in between. */
internal object StoresLock {
    val mutex = Mutex()
}
