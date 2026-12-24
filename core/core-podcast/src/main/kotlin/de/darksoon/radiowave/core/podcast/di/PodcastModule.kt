// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.db.PodcastBackupDao
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastMigrations
import de.darksoon.radiowave.core.podcast.chapters.ChaptersLoader
import de.darksoon.radiowave.core.podcast.discover.AppleChartsClient
import de.darksoon.radiowave.core.podcast.discover.DiscoverSettings
import de.darksoon.radiowave.core.podcast.net.StoreCountry
import de.darksoon.radiowave.core.podcast.net.SystemUnmeteredCheck
import de.darksoon.radiowave.core.podcast.net.UnmeteredCheck
import de.darksoon.radiowave.core.podcast.discover.PodcastCharts
import de.darksoon.radiowave.core.podcast.discover.PodcastDiscovery
import de.darksoon.radiowave.core.podcast.discover.PodcastSignalsStore
import de.darksoon.radiowave.core.podcast.discover.PodrollPreviewLoader
import de.darksoon.radiowave.core.podcast.download.CleanupLog
import de.darksoon.radiowave.core.podcast.download.DownloadCleaner
import de.darksoon.radiowave.core.podcast.download.DownloadFiles
import de.darksoon.radiowave.core.podcast.download.DownloadRunner
import de.darksoon.radiowave.core.podcast.download.DownloadSettings
import de.darksoon.radiowave.core.podcast.download.EpisodeDownloader
import de.darksoon.radiowave.core.podcast.download.EpisodeInUse
import de.darksoon.radiowave.core.podcast.download.PodcastDownloadManager
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import de.darksoon.radiowave.core.podcast.feed.OkHttpFeedFetcher
import de.darksoon.radiowave.core.podcast.search.ITunesPodcastSearch
import de.darksoon.radiowave.core.podcast.search.PodcastSearch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PodcastModule {

    /** Same user agent as the radio streams (README privacy table). */
    const val USER_AGENT = "RadioWave/1.0"

    @Provides
    @Singleton
    fun providePodcastDatabase(@ApplicationContext context: Context): PodcastDatabase =
        Room.databaseBuilder(context, PodcastDatabase::class.java, PodcastDatabase.NAME)
            .addMigrations(*PodcastMigrations.ALL)
            .build()

    @Provides
    fun providePodcastDao(database: PodcastDatabase): PodcastDao = database.podcastDao()

    @Provides
    fun providePodcastBackupDao(database: PodcastDatabase): PodcastBackupDao = database.podcastBackupDao()

    /**
     * Client for feeds, the iTunes directory and episode audio: the app-wide client plus the
     * RadioWave user agent and timeouts that suit large feeds on slow connections. No cookies,
     * no extra headers — feed hosts only see the IP address and the user agent.
     */
    @Provides
    @Singleton
    @Named("podcast")
    fun providePodcastHttpClient(okHttpClient: OkHttpClient): OkHttpClient =
        okHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
            }
            .build()

    @Provides
    @Singleton
    fun provideFeedFetcher(@Named("podcast") client: OkHttpClient): FeedFetcher = OkHttpFeedFetcher(client)

    @Provides
    @Singleton
    fun providePodcastSearch(@Named("podcast") client: OkHttpClient, json: Json, country: StoreCountry): PodcastSearch =
        ITunesPodcastSearch(client, json, countryProvider = country::current)

    @Provides
    @Singleton
    fun providePodcastRepository(
        dao: PodcastDao,
        fetcher: FeedFetcher,
        downloadManager: PodcastDownloadManager,
        signals: PodcastSignalsStore,
        unmetered: UnmeteredCheck,
    ): PodcastRepository = PodcastRepository(
        dao,
        fetcher,
        newEpisodesListener = downloadManager,
        metadataListener = signals,
        isUnmetered = unmetered::isUnmetered,
    )

    @Provides
    @Singleton
    fun provideStoreCountry(): StoreCountry = StoreCountry()

    @Provides
    @Singleton
    fun provideUnmeteredCheck(@ApplicationContext context: Context): UnmeteredCheck = SystemUnmeteredCheck(context)

    @Provides
    @Singleton
    fun provideDiscoverSettings(@ApplicationContext context: Context): DiscoverSettings = DiscoverSettings(context)

    // --- Discover: charts, local suggestions (files under noBackupFilesDir, rebuilt on demand) ---

    private fun discoverDir(context: Context) = File(context.noBackupFilesDir, "podcast_discover")

    @Provides
    @Singleton
    fun providePodcastCharts(@Named("podcast") client: OkHttpClient, json: Json): PodcastCharts =
        AppleChartsClient(client, json)

    @Provides
    @Singleton
    fun providePodcastDiscovery(
        @ApplicationContext context: Context,
        charts: PodcastCharts,
        json: Json,
        country: StoreCountry,
    ): PodcastDiscovery = PodcastDiscovery(charts, File(discoverDir(context), "charts"), json, country::current)

    @Provides
    @Singleton
    fun providePodcastSignalsStore(@ApplicationContext context: Context, json: Json): PodcastSignalsStore =
        PodcastSignalsStore(File(discoverDir(context), "signals.json"), json)

    @Provides
    @Singleton
    fun providePodrollPreviewLoader(
        @ApplicationContext context: Context,
        @Named("podcast") client: OkHttpClient,
        json: Json,
    ): PodrollPreviewLoader = PodrollPreviewLoader(client, File(discoverDir(context), "podroll.json"), json)

    @Provides
    @Singleton
    fun provideDownloadFiles(@ApplicationContext context: Context): DownloadFiles =
        DownloadFiles(File(context.filesDir, DownloadFiles.DIRECTORY_NAME))

    @Provides
    @Singleton
    fun provideDownloadSettings(@ApplicationContext context: Context): DownloadSettings = DownloadSettings(context)

    @Provides
    @Singleton
    fun provideEpisodeQueue(@ApplicationContext context: Context, dao: PodcastDao): EpisodeQueue = EpisodeQueue(context, dao)

    @Provides
    @Singleton
    fun provideEpisodeInUse(): EpisodeInUse = EpisodeInUse()

    @Provides
    @Singleton
    fun provideCleanupLog(@ApplicationContext context: Context): CleanupLog = CleanupLog(context)

    /** The database only on demand: with all cleanup rules off it stays closed. */
    @Provides
    @Singleton
    fun provideDownloadCleaner(
        dao: Provider<PodcastDao>,
        files: DownloadFiles,
        settings: DownloadSettings,
        inUse: EpisodeInUse,
        log: CleanupLog,
    ): DownloadCleaner = DownloadCleaner({ dao.get() }, files, settings, inUse, log)

    @Provides
    @Singleton
    fun providePodcastDownloadManager(
        @ApplicationContext context: Context,
        dao: PodcastDao,
        files: DownloadFiles,
        settings: DownloadSettings,
    ): PodcastDownloadManager = PodcastDownloadManager(context, dao, files, settings)

    /** Episode files are large: the plain podcast client without a whole-call limit. */
    @Provides
    fun provideDownloadRunner(
        dao: PodcastDao,
        files: DownloadFiles,
        @Named("podcast") client: OkHttpClient,
    ): DownloadRunner = DownloadRunner(dao, files, EpisodeDownloader(client))

    @Provides
    @Singleton
    fun provideChaptersLoader(@Named("podcast") client: OkHttpClient): ChaptersLoader = ChaptersLoader(client)
}
