package org.example.project.core.utils

import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

import androidx.compose.runtime.Composable
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.example.project.core.data.AuthRepository
import org.example.project.core.data.CatalogRepository

internal data class LiveRouteStatus(
    val active: Boolean = false,
    val location: Location? = null,
    val traveled: List<Location> = emptyList(),
    val message: String = "Compartilhamento desligado.",
    val hasError: Boolean = false
)

internal interface LiveRouteSharing {
    val worksInBackground: Boolean
    val status: StateFlow<LiveRouteStatus>
    fun start(tracker: LocationTracker)
    fun stop()
}

@Composable
internal expect fun rememberLiveRouteSharing(): LiveRouteSharing

/** The native host owns this session across screen lock and recomposition. */
internal class LiveRouteSession {
    private class Route(val id: String, val userId: String, var job: Job? = null)
    private data class Fix(val location: Location, val obtained: TimeMark = TimeSource.Monotonic.markNow())

    private var route: Route? = null
    private val mutableStatus = MutableStateFlow(LiveRouteStatus())
    val status: StateFlow<LiveRouteStatus> = mutableStatus

    @OptIn(ExperimentalUuidApi::class)
    fun reserve(): String? {
        if (route != null) return null
        val userId = (AuthRepository.sessionStatus.value as? SessionStatus.Authenticated)?.session?.user?.id
        if (userId == null) {
            mutableStatus.value = LiveRouteStatus(
                message = "Entre novamente para compartilhar a localização.",
                hasError = true
            )
            return null
        }
        return Uuid.random().toString().also { id ->
            route = Route(id, userId)
            mutableStatus.value = LiveRouteStatus(active = true, message = "Aguardando localização do aparelho…")
        }
    }

    fun fail(id: String, message: String) {
        if (route?.id != id) return
        stop()
        mutableStatus.value = LiveRouteStatus(message = message, hasError = true)
    }

    fun stop() {
        val previous = route ?: return
        route = null
        previous.job?.cancel()
        mutableStatus.value = LiveRouteStatus()
    }

    fun start(scope: CoroutineScope, id: String, tracker: LocationTracker, background: Boolean): Job? {
        val active = route?.takeIf { it.id == id && it.job == null } ?: return null
        val job = scope.launch(start = CoroutineStart.LAZY) { publish(active, tracker, background) }
        active.job = job
        job.invokeOnCompletion {
            if (route === active) {
                route = null
                if (mutableStatus.value.active) mutableStatus.value = LiveRouteStatus()
            }
        }
        job.start()
        return job
    }

    private suspend fun publish(active: Route, tracker: LocationTracker, background: Boolean) = coroutineScope {
        val updates = Channel<Fix>(Channel.CONFLATED)
        val authWatch = launch {
            AuthRepository.sessionStatus.collect { status ->
                val user = (status as? SessionStatus.Authenticated)?.session?.user?.id
                if (status is SessionStatus.NotAuthenticated ||
                    status is SessionStatus.Authenticated && user != active.userId
                ) {
                    active.job?.cancel()
                }
            }
        }
        var startedOnServer = false
        var traveled = emptyList<Location>()
        try {
            // Start the location source while the vendor is still in the app.
            ensureActive()
            if (background) tracker.startBackgroundTracking { updates.trySend(Fix(it)) }
            else tracker.startTracking { updates.trySend(Fix(it)) }

            startedOnServer = true
            val begun = CatalogRepository.beginMapSession(active.id)
            if (begun is UiState.Error) {
                mutableStatus.value = LiveRouteStatus(message = begun.message, hasError = true)
                return@coroutineScope
            }
            while (true) {
                val fix = withTimeoutOrNull(20_000) { updates.receive() }
                if (fix == null || fix.obtained.elapsedNow() > 20.seconds) {
                    mutableStatus.value = LiveRouteStatus(
                        active = true,
                        traveled = traveled,
                        message = "Sem sinal recente de GPS. Confira a localização do aparelho.",
                        hasError = true
                    )
                    continue
                }
                val position = fix.location
                val sent = CatalogRepository.publishMapPosition(active.id, position)
                mutableStatus.value = when (sent) {
                    is UiState.Success -> {
                        if (traveled.lastOrNull() != position) traveled = traveled + position
                        LiveRouteStatus(
                            active = true,
                            location = position,
                            traveled = traveled,
                            message = if (background) "Localização compartilhada, inclusive com a tela bloqueada."
                            else "Sua localização aparece no mapa."
                        )
                    }
                    is UiState.Error -> LiveRouteStatus(
                        active = true,
                        location = position,
                        traveled = traveled,
                        message = sent.message,
                        hasError = true
                    )
                    UiState.Loading -> mutableStatus.value
                }
                delay(5_000)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            mutableStatus.value = LiveRouteStatus(message = "Não foi possível iniciar o GPS.", hasError = true)
        } finally {
            authWatch.cancel()
            tracker.stopTracking()
            updates.close()
            if (startedOnServer) withContext(NonCancellable) {
                withTimeoutOrNull(5_000) { CatalogRepository.endMapSession(active.id) }
            }
        }
    }
}
