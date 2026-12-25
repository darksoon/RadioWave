// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.rememberConstraintsSizeResolver
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import de.darksoon.radiowave.core.model.search.SuggestionPolicy
import de.darksoon.radiowave.core.ui.logo.HomepageLogo

/**
 * Station artwork URLs (`favicon`) come from the community-editable Radio Browser API, the
 * same trust level as `streamUrl` — but unlike `streamUrl`, this field was historically never
 * scheme-checked before reaching Coil, whose default loader also resolves `file://`/`content://`
 * URIs. A malicious/misconfigured `favicon` value could otherwise read local app files or
 * another app's exported content provider into the rendered image.
 *
 * Public because it is THE scheme guard for every image URL handed to Coil — screens that
 * call SubcomposeAsyncImage directly (e.g. the fullscreen player's cover/blur background)
 * must funnel their URLs through this same helper instead of growing private copies
 * (audit 2026-07-18, H1/D1).
 *
 * Also null for the few logos that are not shown, see [SuggestionPolicy.isHiddenLogo].
 */
fun String?.asSafeHttpImageUrl(): String? {
    if (isNullOrBlank() || SuggestionPolicy.isHiddenLogo(this)) return null
    val scheme = runCatching { Uri.parse(this).scheme }.getOrNull()?.lowercase()
    return if (scheme == "http" || scheme == "https") this else null
}

/**
 * Station logo. With [homepageUrl], a missing or broken [imageUrl] falls back to the logo
 * found on the station's homepage ([HomepageLogo], resolved and cached by the app-wide
 * image loader; subject to the privacy switch and the Wi-Fi-only rule).
 *
 * With [fromCacheOnly] nothing is loaded from the internet: a picture not stored yet stays at [error].
 */
@Composable
fun StationLogoImage(
    imageUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    homepageUrl: String? = null,
    fromCacheOnly: Boolean = false,
    loading: @Composable () -> Unit = {},
    error: @Composable () -> Unit = loading,
) {
    val context = LocalContext.current
    val safeImageUrl = imageUrl.asSafeHttpImageUrl()
    val safeHomepageUrl = homepageUrl.asSafeHttpImageUrl()
    var useHomepage by remember(safeImageUrl, safeHomepageUrl) {
        mutableStateOf(safeImageUrl == null && safeHomepageUrl != null)
    }
    val model: Any? = if (useHomepage && safeHomepageUrl != null) HomepageLogo(safeHomepageUrl) else safeImageUrl
    // Decode at the size it is shown: without this Coil keeps the original (a 3000 px podcast
    // cover is 36 MB in memory) because the painter alone knows no size.
    val sizeResolver = rememberConstraintsSizeResolver()
    val request = remember(model, context, sizeResolver, fromCacheOnly) {
        ImageRequest.Builder(context)
            .data(model)
            .crossfade(200)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(if (fromCacheOnly) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .allowHardware(true)
            .size(sizeResolver)
            // A larger copy already in memory is good enough.
            .precision(Precision.INEXACT)
            .scale(Scale.FILL)
            .build()
    }
    val painter = rememberAsyncImagePainter(model = request)
    val state by painter.state.collectAsState()
    val canFallBack = !useHomepage && safeHomepageUrl != null
    LaunchedEffect(state, canFallBack) {
        if (canFallBack && state is AsyncImagePainter.State.Error) useHomepage = true
    }

    Box(modifier = modifier) {
        Image(
            painter = painter,
            contentDescription = contentDescription,
            modifier = Modifier
                .fillMaxSize()
                .then(sizeResolver),
            contentScale = contentScale,
        )

        when (state) {
            is AsyncImagePainter.State.Error -> if (canFallBack) loading() else error()
            is AsyncImagePainter.State.Loading -> loading()
            else -> Unit
        }
    }
}

