// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.database.dao.RadioBackupDao
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.reminder.ProgramReminders
import de.darksoon.radiowave.core.podcast.backup.PodcastBackupStore
import kotlinx.coroutines.flow.first
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object BackupModule {

    private fun journalFile(context: Context) = File(context.noBackupFilesDir, "restore/journal.json")

    /**
     * Whether BackupManager.finishInterrupted has anything to do. Asked at every app start, so
     * without creating the manager and all the stores behind it.
     */
    fun hasInterruptedRestore(context: Context): Boolean =
        journalFile(context).parentFile?.list().orEmpty().isNotEmpty()

    @Provides
    @Singleton
    fun provideBackupManager(
        @ApplicationContext context: Context,
        radioDao: RadioBackupDao,
        settings: SettingsRepository,
        songs: SavedTracksRepository,
        reminders: ProgramReminders,
        podcasts: PodcastBackupStore,
    ): BackupManager = BackupManager(
        stores = listOf(
            RadioDatabaseStore(radioDao, settings),
            SavedSongsStore(songs),
            SettingsStore(settings, podcasts),
            AlarmStore(settings, reminders),
            PodcastStore(podcasts),
        ),
        // Not in Android's own backups: it only means something in this installation.
        journal = RestoreJournal(journalFile(context)),
        appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty(),
        // Reminders plan themselves when they are stored.
        onRestored = { AlarmScheduler.update(context, settings.data.first()) },
    )
}
