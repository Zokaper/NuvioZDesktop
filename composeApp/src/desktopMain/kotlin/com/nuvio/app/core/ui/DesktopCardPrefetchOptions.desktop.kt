package com.nuvio.app.core.ui

import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale

/** The same decode [NuvioAsyncImage] asks for, so a prefetched poster is the one the card then draws. */
internal actual fun ImageRequest.Builder.applyDesktopCardPrefetchOptions(
    animated: Boolean,
): ImageRequest.Builder = apply {
    if (IsWindowsDesktop) size(MaxDesktopSourceSizePx)
    scale(Scale.FILL)
    precision(Precision.INEXACT)
    if (animated) {
        extras[NuvioAnimatedImageKey] = true
        memoryCacheKeyExtra("nuvio.animated", "true")
    }
}
