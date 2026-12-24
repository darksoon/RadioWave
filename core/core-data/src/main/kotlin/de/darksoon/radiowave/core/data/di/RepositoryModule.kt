// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.repository.CoverArtRepository
import de.darksoon.radiowave.core.data.repository.CoverArtRepositoryImpl
import de.darksoon.radiowave.core.data.repository.CustomStationRepository
import de.darksoon.radiowave.core.data.repository.CustomStationRepositoryImpl
import de.darksoon.radiowave.core.data.repository.DataStoreProgramReminderStore
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.FavoriteRepositoryImpl
import de.darksoon.radiowave.core.data.repository.OfflineFirstStationRepository
import de.darksoon.radiowave.core.data.repository.ProgramReminderStore
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.RecentRepositoryImpl
import de.darksoon.radiowave.core.data.repository.SavedTracksBackup
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.StationRepository

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    abstract fun bindStationRepository(
        impl: OfflineFirstStationRepository,
    ): StationRepository

    @Binds
    abstract fun bindFavoriteRepository(
        impl: FavoriteRepositoryImpl,
    ): FavoriteRepository

    @Binds
    abstract fun bindSavedTracksBackup(
        impl: SavedTracksRepository,
    ): SavedTracksBackup

    @Binds
    abstract fun bindRecentRepository(
        impl: RecentRepositoryImpl,
    ): RecentRepository

    @Binds
    abstract fun bindCoverArtRepository(
        impl: CoverArtRepositoryImpl,
    ): CoverArtRepository

    @Binds
    abstract fun bindCustomStationRepository(
        impl: CustomStationRepositoryImpl,
    ): CustomStationRepository

    @Binds
    abstract fun bindProgramReminderStore(
        impl: DataStoreProgramReminderStore,
    ): ProgramReminderStore
}

