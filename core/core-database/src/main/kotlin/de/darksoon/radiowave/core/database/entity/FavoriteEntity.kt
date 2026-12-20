// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Entity for favorite stations.
 */
@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey
    val stationUuid: String,
    val stationName: String,
    val streamUrl: String,
    val homepageUrl: String? = null,
    val faviconUrl: String? = null,
    val country: String? = null,
    val countryCode: String? = null,
    val language: String? = null,
    val tags: String? = null,
    val codec: String? = null,
    val bitrate: Int? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val sortOrder: Int = 0,
    /** Folder this favorite belongs to ([FavoriteFolderEntity.id]), null = no folder. */
    val folderId: Long? = null,
)

