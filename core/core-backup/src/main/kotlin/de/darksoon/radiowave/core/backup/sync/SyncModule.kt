// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.database.dao.RadioBackupDao
import de.darksoon.radiowave.core.podcast.backup.PodcastBackupStore
import okhttp3.OkHttpClient
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SyncModule {

    private fun stateFile(context: Context) = File(context.noBackupFilesDir, "sync/state.json")

    /** Asked at every app start, so without creating the manager and the stores behind it. */
    fun isOn(context: Context): Boolean = stateFile(context).parentFile?.list().orEmpty().isNotEmpty()

    @Provides
    @Singleton
    fun provideSyncManager(
        @ApplicationContext context: Context,
        radioDao: RadioBackupDao,
        songs: SavedTracksRepository,
        settings: SettingsRepository,
        podcasts: PodcastBackupStore,
        okHttpClient: OkHttpClient,
    ): SyncManager = SyncManager(
        local = SyncLocalData(radioDao, songs, settings, podcasts),
        server = SyncServer(okHttpClient),
        stateFile = SyncStateFile(stateFile(context)),
    )
}
