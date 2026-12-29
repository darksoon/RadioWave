// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Requests from outside the search screen (launcher shortcut, home screen). Not a navigation
 * argument: returning to the tab restores its saved state and would drop a new argument.
 */
object BrowseRequests {
    internal sealed interface Request {
        /** Start typing right away. */
        data object Type : Request
        data class Genre(val tag: String) : Request
    }

    private val _pending = MutableStateFlow<Request?>(null)
    internal val pending: StateFlow<Request?> = _pending.asStateFlow()

    fun openKeyboard() {
        _pending.value = Request.Type
    }

    fun openGenre(tag: String) {
        _pending.value = Request.Genre(tag)
    }

    internal fun consume(request: Request) {
        _pending.compareAndSet(request, null)
    }
}
