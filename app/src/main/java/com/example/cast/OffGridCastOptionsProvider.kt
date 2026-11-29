package com.example.cast

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions

/**
 * Provides Google Cast SDK configuration using Google's Default Media Receiver so
 * Chromecast, Google TV, Android TV, and Nest speakers can play local audio streams
 * hosted over the phone's Wi-Fi LAN without requiring a custom hosted receiver app.
 *
 * Disables Cast SDK's built-in shadow MediaSession and notification so OffGrid's
 * Media3 MediaSession remains the single high-resolution notification owner while casting.
 */
class OffGridCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val castMediaOptions = CastMediaOptions.Builder()
            .setNotificationOptions(null)
            .setMediaSessionEnabled(false)
            .build()
        return CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setCastMediaOptions(castMediaOptions)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
