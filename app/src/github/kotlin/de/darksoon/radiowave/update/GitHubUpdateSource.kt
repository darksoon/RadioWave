// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import de.darksoon.radiowave.core.data.update.AvailableUpdate
import de.darksoon.radiowave.core.data.update.UpdateSource
import de.darksoon.radiowave.core.data.update.UpdateStore
import de.darksoon.radiowave.core.model.update.AppVersion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * GitHub edition: looks at the latest release at most once per calendar day and opens the
 * release page in the browser. It neither downloads nor installs anything.
 *
 * An earlier updater (removed in 1.0.2 and 1.0.4) installed the APK itself, which needed an
 * extra permission, and reported every version other than the installed one as an update.
 */
internal class GitHubUpdateSource(
    private val store: UpdateStore,
    /** Null when the installed version has no readable number; then there is never a hint. */
    private val installed: AppVersion?,
    /** Google Play looks after this installation; it must not be pointed to GitHub. */
    private val fromPlayStore: Boolean,
    private val isOnline: () -> Boolean,
    private val today: () -> Long,
    private val latest: suspend () -> AppVersion?,
) : UpdateSource {

    override val update: Flow<AvailableUpdate?> = store.state
        .map { state ->
            val known = AppVersion.parse(state.knownVersion)
            if (installed == null || fromPlayStore || known == null || known <= installed) {
                null
            } else {
                AvailableUpdate(id = known.toString())
            }
        }
        .distinctUntilChanged()

    override suspend fun refresh() {
        if (installed == null || fromPlayStore || !isOnline()) return
        if (!claimToday()) return
        val found = latest() ?: return
        store.update { it.copy(knownVersion = found.toString()) }
    }

    /** Noted before asking, so that a failed or interrupted request counts as well. */
    private suspend fun claimToday(): Boolean {
        val day = today()
        var claimed = false
        store.update { state ->
            claimed = state.lastLookDay != day
            if (claimed) state.copy(lastLookDay = day) else state
        }
        return claimed
    }

    override suspend fun start(activity: Activity) {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASE_PAGE)))
    }

    companion object {
        const val RELEASE_PAGE = "https://github.com/darksoon/RadioWave/releases/latest"
        const val PLAY_STORE_PACKAGE = "com.android.vending"
    }
}
