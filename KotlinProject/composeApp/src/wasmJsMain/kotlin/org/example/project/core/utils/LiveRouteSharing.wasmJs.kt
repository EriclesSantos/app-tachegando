package org.example.project.core.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope

@Composable
internal actual fun rememberLiveRouteSharing(): LiveRouteSharing {
    val scope = rememberCoroutineScope()
    return remember(scope) {
        val session = LiveRouteSession()
        object : LiveRouteSharing {
            override val worksInBackground = false
            override val status = session.status

            override fun start(tracker: LocationTracker) {
                val id = session.reserve() ?: return
                session.start(scope, id, tracker, background = false)
            }

            override fun stop() = session.stop()
        }
    }
}
