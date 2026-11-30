package org.example.project.core.utils

import androidx.compose.runtime.Composable

interface LocationTracker {
    val supportsTracking: Boolean get() = true
    suspend fun requestLocationPermission(): Boolean = true
    suspend fun getCurrentLocation(): Location?
    fun startTracking(onLocationUpdate: (Location) -> Unit)
    fun startBackgroundTracking(onLocationUpdate: (Location) -> Unit) = startTracking(onLocationUpdate)
    fun stopTracking()
}

@Composable
expect fun rememberLocationTracker(): LocationTracker
