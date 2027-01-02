// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.network

import de.darksoon.radiowave.core.network.dto.ITunesSearchResponse
import retrofit2.http.GET
import retrofit2.http.Query

/**
 * Retrofit API interface for iTunes Search API.
 */
interface ITunesSearchApi {

    @GET("search")
    suspend fun search(
        @Query("term") term: String,
        @Query("media") media: String = "music",
        @Query("limit") limit: Int = 1,
        @Query("country") country: String = "US",
    ): ITunesSearchResponse
}
