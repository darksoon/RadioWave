// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One-shot "is Android Auto (or Automotive) connected right now?" for code outside the service. */
object CarProjection {
    suspend fun isConnected(context: Context, timeoutMs: Long = 1_500L): Boolean =
        withContext(Dispatchers.Main) {
            val type = CarConnection(context.applicationContext).type
            var observer: Observer<Int>? = null
            try {
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine { cont ->
                        val once = Observer<Int> { value ->
                            if (cont.isActive) cont.resume(value != CarConnection.CONNECTION_TYPE_NOT_CONNECTED)
                        }
                        observer = once
                        type.observeForever(once)
                    }
                } ?: false
            } catch (error: RuntimeException) {
                false
            } finally {
                // Still on the main thread here (withContext), as LiveData requires.
                observer?.let(type::removeObserver)
            }
        }
}
