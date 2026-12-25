// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.update

import android.content.Context
import android.util.Log
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.update.AppVersion
import de.darksoon.radiowave.core.model.update.WhatsNewPolicy
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Another dialog that may want to appear when the app opens. While one of them is [pending],
 * "What's new" stays away. Contribute with `@Provides @IntoSet`.
 */
interface StartupDialog {
    val pending: Flow<Boolean>
}

/** The installation as this process found it. Read before anything else of the app runs. */
data class InstalledApp(
    val versionName: String,
    /** Android has updated the app at least once since it was installed. */
    val updated: Boolean,
    val ran1024: Boolean,
) {
    companion object {
        /**
         * Written by every start of 1.0.24 and later (MissedAlarms), never by older versions.
         * This version writes it as well, therefore [read] has to come first.
         */
        const val TRACE_OF_1_0_24 = "shared_prefs/alarm_watch.xml"

        fun read(context: Context): InstalledApp? = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            InstalledApp(
                versionName = info.versionName.orEmpty(),
                updated = info.lastUpdateTime > info.firstInstallTime,
                ran1024 = File(context.applicationInfo.dataDir, TRACE_OF_1_0_24).exists(),
            )
        }.getOrNull()
    }
}

/** "What's new in this version": due once after an update, always available in the settings. */
@Singleton
class WhatsNew @Inject constructor(
    private val store: UpdateStore,
    private val settingsRepository: SettingsRepository,
    dialogs: Set<@JvmSuppressWildcards StartupDialog>,
) {
    /** Not shown yet since the last update. */
    val due: Flow<Boolean> = store.state.map { it.whatsNewDue }.distinctUntilChanged()

    /** Version the user came from with the last update; null = none recorded. */
    val updatedFrom: Flow<AppVersion?> = store.state.map { AppVersion.parse(it.updatedFrom) }.distinctUntilChanged()

    val otherDialogPending: Flow<Boolean> =
        if (dialogs.isEmpty()) flowOf(false) else combine(dialogs.map { it.pending }) { pending -> pending.any { it } }

    /** Every process start, also without the app being opened. */
    suspend fun onAppStart(app: InstalledApp) {
        try {
            val introductionDone = settingsRepository.data.first().firstRunOnboardingDone
            store.update { state ->
                if (state.lastVersion == app.versionName) return@update state
                val from = WhatsNewPolicy.updatedFrom(
                    last = state.lastVersion,
                    current = app.versionName,
                    updatedSinceInstall = app.updated,
                    introductionDone = introductionDone,
                    ran1024 = app.ran1024,
                )
                when {
                    from == null -> state.copy(lastVersion = app.versionName)
                    // Updated twice without opening the app: still count from the first one.
                    state.whatsNewDue -> state.copy(lastVersion = app.versionName)
                    else -> state.copy(
                        lastVersion = app.versionName,
                        updatedFrom = from.toString(),
                        whatsNewDue = true,
                    )
                }
            }
        } catch (error: IOException) {
            Log.w("RadioWave", "Could not record the app version", error)
        }
    }

    suspend fun markShown() {
        try {
            store.update { it.copy(whatsNewDue = false) }
        } catch (error: IOException) {
            Log.w("RadioWave", "Could not remember that the news were shown", error)
        }
    }
}
