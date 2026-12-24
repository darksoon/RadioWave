// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.update

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class UpdateModule {
    @Binds
    @Singleton
    abstract fun bindUpdateStore(store: DataStoreUpdateStore): UpdateStore

    /** Empty unless another module contributes a dialog. */
    @Multibinds
    abstract fun startupDialogs(): Set<StartupDialog>
}
