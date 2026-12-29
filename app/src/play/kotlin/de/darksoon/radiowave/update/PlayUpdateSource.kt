// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import com.google.android.gms.tasks.Task
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.ActivityResult
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import de.darksoon.radiowave.core.data.update.AvailableUpdate
import de.darksoon.radiowave.core.data.update.AvailableUpdate.Phase
import de.darksoon.radiowave.core.data.update.UpdateSource
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Play edition: asks the Play Store app on this device. "Update" starts the flexible flow
 * (download in the background, the radio keeps playing); the restart that installs it is a
 * second tap by the user. Whatever does not work ends on the store page. Without the Play
 * Store, or when the app was not installed from it, there is no hint.
 */
internal class PlayUpdateSource(
    private val packageName: String,
    createManager: () -> AppUpdateManager,
) : UpdateSource {
    private val manager by lazy(createManager)

    private val mutableUpdate = MutableStateFlow<AvailableUpdate?>(null)
    override val update: StateFlow<AvailableUpdate?> = mutableUpdate.asStateFlow()

    private val listener: InstallStateUpdatedListener = InstallStateUpdatedListener { state ->
        mutableUpdate.update { it?.copy(phase = phaseOf(state.installStatus())) }
        if (phaseOf(state.installStatus()) != Phase.LOADING) stopListening()
    }
    private var listening = false

    override suspend fun refresh() {
        val info = manager.appUpdateInfo.resultOrNull() ?: return
        show(info)
    }

    override suspend fun start(activity: Activity) {
        if (update.value?.phase == Phase.READY) {
            // Restarts the app; the hint says so.
            if (!manager.completeUpdate().succeeds()) openStorePage(activity)
            return
        }
        val info = manager.appUpdateInfo.resultOrNull() ?: return openStorePage(activity)
        show(info)
        when (update.value?.phase) {
            // Downloaded or loading meanwhile: the hint now shows it, nothing starts unasked.
            Phase.READY, Phase.LOADING -> return
            Phase.AVAILABLE -> Unit
            null -> return openStorePage(activity)
        }
        if (!info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) return openStorePage(activity)
        startListening()
        val result = manager
            .startUpdateFlow(info, activity, AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build())
            .resultOrNull()
        if (result == Activity.RESULT_OK) return
        stopListening()
        // RESULT_CANCELED: the user said no, the hint stays.
        if (result == null || result == ActivityResult.RESULT_IN_APP_UPDATE_FAILED) openStorePage(activity)
    }

    private fun show(info: AppUpdateInfo) {
        mutableUpdate.value = updateOf(info.availableVersionCode(), info.updateAvailability(), info.installStatus())
        // Download started earlier, e.g. before the app was closed.
        if (update.value?.phase == Phase.LOADING) startListening()
    }

    private fun startListening(): Unit = synchronized(listener) {
        if (!listening) manager.registerListener(listener)
        listening = true
    }

    private fun stopListening(): Unit = synchronized(listener) {
        if (listening) manager.unregisterListener(listener)
        listening = false
    }

    private fun openStorePage(activity: Activity) {
        val app = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
            .setPackage("com.android.vending")
        try {
            activity.startActivity(app)
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName")),
            )
        }
    }

    companion object {
        internal fun updateOf(versionCode: Int, availability: Int, installStatus: Int): AvailableUpdate? {
            val phase = phaseOf(installStatus)
            val offered = availability == UpdateAvailability.UPDATE_AVAILABLE ||
                availability == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
            return if (offered || phase != Phase.AVAILABLE) AvailableUpdate(versionCode.toString(), phase) else null
        }

        internal fun phaseOf(installStatus: Int): Phase = when (installStatus) {
            InstallStatus.DOWNLOADED -> Phase.READY
            InstallStatus.PENDING, InstallStatus.DOWNLOADING, InstallStatus.INSTALLING -> Phase.LOADING
            // Unknown, failed or cancelled: can be started (again).
            else -> Phase.AVAILABLE
        }
    }
}

private val DIRECT = Executor { it.run() }

/** The result, or null when the task failed. */
private suspend fun <T : Any> Task<T>.resultOrNull(): T? = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener(DIRECT) { task -> continuation.resume(if (task.isSuccessful) task.result else null) }
}

private suspend fun Task<Void>.succeeds(): Boolean = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener(DIRECT) { task -> continuation.resume(task.isSuccessful) }
}
