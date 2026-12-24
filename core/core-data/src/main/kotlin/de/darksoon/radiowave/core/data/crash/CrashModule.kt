// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import de.darksoon.radiowave.core.data.update.StartupDialog

@Module
@InstallIn(SingletonComponent::class)
object CrashModule {
    /** The question about a crash report comes first; "What's new" waits for it. */
    @Provides
    @IntoSet
    fun crashQuestion(reports: CrashReports): StartupDialog = object : StartupDialog {
        override val pending = reports.pending
    }
}
