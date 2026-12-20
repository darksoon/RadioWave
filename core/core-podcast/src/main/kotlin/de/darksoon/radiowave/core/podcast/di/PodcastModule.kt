// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import de.darksoon.radiowave.core.podcast.feed.OkHttpFeedFetcher
import de.darksoon.radiowave.core.podcast.search.ITunesPodcastSearch
import de.darksoon.radiowave.core.podcast.search.PodcastSearch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PodcastModule {

    /** Same user agent as the radio streams (README privacy table). */
    const val USER_AGENT = "RadioWave/1.0"

    @Provides
    @Singleton
    fun providePodcastDatabase(@ApplicationContext context: Context): PodcastDatabase =
        Room.databaseBuilder(context, PodcastDatabase::class.java, PodcastDatabase.NAME).build()

    @Provides
    fun providePodcastDao(database: PodcastDatabase): PodcastDao = database.podcastDao()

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
    fun providePodcastSearch(@Named("podcast") client: OkHttpClient, json: Json): PodcastSearch =
        ITunesPodcastSearch(client, json)

    @Provides
    @Singleton
    fun providePodcastRepository(dao: PodcastDao, fetcher: FeedFetcher): PodcastRepository =
        PodcastRepository(dao, fetcher)
}
