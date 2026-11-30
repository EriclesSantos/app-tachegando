package org.example.project.core.utils

import kotlin.coroutines.resume

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLAuthorizationStatus
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLDistanceFilterNone
import platform.CoreLocation.kCLLocationAccuracyBest
import platform.Foundation.NSError
import platform.darwin.NSObject

@OptIn(ExperimentalForeignApi::class)
private class IosLocationTracker : NSObject(), LocationTracker, CLLocationManagerDelegateProtocol {
    private val manager = CLLocationManager()
    private var permissionResult: CancellableContinuation<Boolean>? = null
    private var positionResult: CancellableContinuation<Location?>? = null
    private var onFix: ((Location) -> Unit)? = null

    init {
        manager.delegate = this
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = kCLDistanceFilterNone
    }

    override suspend fun requestLocationPermission(): Boolean {
        val status = manager.authorizationStatus
        if (status != kCLAuthorizationStatusNotDetermined) return status.permitsLocation()
        return suspendCancellableCoroutine { continuation ->
            permissionResult?.cancel()
            permissionResult = continuation
            continuation.invokeOnCancellation {
                if (permissionResult === continuation) permissionResult = null
            }
            manager.requestWhenInUseAuthorization()
        }
    }

    override suspend fun getCurrentLocation(): Location? {
        if (!requestLocationPermission()) return null
        return withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { continuation ->
                positionResult?.cancel()
                positionResult = continuation
                continuation.invokeOnCancellation {
                    if (positionResult === continuation) positionResult = null
                }
                if (onFix == null) manager.requestLocation()
            }
        }
    }

    override fun startTracking(onLocationUpdate: (Location) -> Unit) =
        startUpdates(background = false, onLocationUpdate)

    override fun startBackgroundTracking(onLocationUpdate: (Location) -> Unit) =
        startUpdates(background = true, onLocationUpdate)

    private fun startUpdates(background: Boolean, callback: (Location) -> Unit) {
        if (!manager.authorizationStatus.permitsLocation()) return
        onFix = callback
        manager.allowsBackgroundLocationUpdates = background
        manager.pausesLocationUpdatesAutomatically = !background
        manager.showsBackgroundLocationIndicator = background
        manager.startUpdatingLocation()
    }

    override fun stopTracking() {
        onFix = null
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        manager.showsBackgroundLocationIndicator = false
        resumePosition(null)
    }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        val status = manager.authorizationStatus
        if (status == kCLAuthorizationStatusNotDetermined) return
        val continuation = permissionResult
        permissionResult = null
        if (continuation?.isActive == true) continuation.resume(status.permitsLocation())
    }

    override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
        val latest = didUpdateLocations.lastOrNull() as? CLLocation ?: return
        if (latest.horizontalAccuracy < 0 || latest.timestamp.timeIntervalSinceNow < -20.0) return
        val fix = latest.coordinate.useContents { Location(latitude, longitude) }
        resumePosition(fix)
        onFix?.invoke(fix)
    }

    override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
        resumePosition(null)
    }

    private fun resumePosition(location: Location?) {
        val continuation = positionResult
        positionResult = null
        if (continuation?.isActive == true) continuation.resume(location)
    }
}

private fun CLAuthorizationStatus.permitsLocation() =
    this == kCLAuthorizationStatusAuthorizedWhenInUse || this == kCLAuthorizationStatusAuthorizedAlways

@Composable
actual fun rememberLocationTracker(): LocationTracker {
    return remember { IosLocationTracker() }
}

private val iosRouteSession = LiveRouteSession()
private val iosRouteScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

private val iosRouteSharing = object : LiveRouteSharing {
    override val worksInBackground = true
    override val status = iosRouteSession.status

    override fun start(tracker: LocationTracker) {
        val id = iosRouteSession.reserve() ?: return
        iosRouteSession.start(iosRouteScope, id, tracker, background = true)
    }

    override fun stop() = iosRouteSession.stop()
}

@Composable
internal actual fun rememberLiveRouteSharing(): LiveRouteSharing = iosRouteSharing
