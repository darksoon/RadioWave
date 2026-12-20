// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.di

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import androidx.media3.common.util.UnstableApi
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.PlayerControllerImpl
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.StreamQualityResolver
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSourceMemory
import de.darksoon.radiowave.core.player.coordination.SharedPreferencesPlaybackSourceMemory
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class PlayerModule {

    @Binds
    @UnstableApi
    abstract fun bindPlayerController(
        impl: PlayerControllerImpl,
    ): PlayerController

    companion object {
        @Provides
        @Singleton
        fun providePlaybackSourceMemory(@ApplicationContext context: Context): PlaybackSourceMemory =
            SharedPreferencesPlaybackSourceMemory(context)

        @Provides
        @Singleton
        fun provideRadioPlayerManager(
            playerController: PlayerController,
            streamQualityResolver: StreamQualityResolver,
            playbackCoordinator: PlaybackCoordinator,
        ): RadioPlayerManager {
            return RadioPlayerManager(
                playerController = playerController,
                streamQualityResolver = streamQualityResolver,
                playbackCoordinator = playbackCoordinator,
            )
        }
    }
}

