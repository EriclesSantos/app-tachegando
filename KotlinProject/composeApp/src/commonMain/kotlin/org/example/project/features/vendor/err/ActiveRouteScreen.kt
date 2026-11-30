package org.example.project.features.vendor.err

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.example.project.core.domain.models.DemandCluster
import org.example.project.core.data.RouteRepository
import org.example.project.core.ui.maps.NativeMap
import org.example.project.core.ui.maps.reserveSpaceAroundHtmlMap
import org.example.project.core.utils.rememberLiveRouteSharing
import org.example.project.core.utils.rememberLocationTracker

@Composable
fun ActiveRouteScreen(
    routeId: String?,
    onStopRoute: () -> Unit
) {
    val engine = remember { ERREngine(RouteRepository()) }
    var clusters by remember { mutableStateOf<List<DemandCluster>>(emptyList()) }
    val tracker = rememberLocationTracker()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sharing = rememberLiveRouteSharing()
    val sharingStatus by sharing.status.collectAsState()
    var permissionError by remember(routeId) { mutableStateOf<String?>(null) }
    var startedOnce by rememberSaveable(routeId) { mutableStateOf(false) }
    var retrySharing by remember(routeId) { mutableIntStateOf(0) }
    var topControlsHeight by remember { mutableIntStateOf(0) }
    var bottomPanelHeight by remember { mutableIntStateOf(0) }

    LaunchedEffect(routeId, retrySharing, lifecycle) {
        permissionError = null
        if (sharing.worksInBackground && (sharingStatus.active || startedOnce && retrySharing == 0)) {
            startedOnce = true
            return@LaunchedEffect
        }
        if (!tracker.supportsTracking) {
            permissionError = "Localização indisponível. No navegador, abra o app por HTTPS."
            return@LaunchedEffect
        }
        if (!tracker.requestLocationPermission()) {
            permissionError = "Autorize a localização para aparecer no mapa."
            return@LaunchedEffect
        }

        if (sharing.worksInBackground) {
            startedOnce = true
            sharing.start(tracker)
        } else {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    sharing.start(tracker)
                    awaitCancellation()
                } finally {
                    sharing.stop()
                }
            }
        }
    }

    LaunchedEffect(routeId) {
        if (routeId == null) return@LaunchedEffect
        while (true) {
            try {
                clusters = engine.processIntents(routeId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Previne crash silencioso
            }
            delay(30000) // Poll a cada 30s
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NativeMap(
            modifier = Modifier.fillMaxSize()
                .reserveSpaceAroundHtmlMap(topControlsHeight, bottomPanelHeight),
            userLocation = sharingStatus.location,
            traveledPoints = sharingStatus.traveled
        )

        // Botão de voltar/encerrar no topo
        Button(
            onClick = {
                sharing.stop()
                onStopRoute()
            },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .onSizeChanged { topControlsHeight = it.height }
                .padding(16.dp)
                .padding(top = 32.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text("Parar", fontWeight = FontWeight.Bold)
        }

        Card(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { bottomPanelHeight = it.height }
                .then(if (routeId == null) Modifier else Modifier.fillMaxHeight(0.45f))
                .padding(8.dp),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 16.dp, bottomEnd = 16.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f))
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    if (routeId == null) "Movimentação livre" else "Clientes perto da rota",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    permissionError ?: sharingStatus.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (permissionError != null || sharingStatus.hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (permissionError != null || sharingStatus.hasError || startedOnce && !sharingStatus.active) {
                    TextButton(onClick = {
                        sharing.stop()
                        retrySharing++
                    }) { Text("Tentar novamente") }
                }

                if (routeId == null) return@Column
                Spacer(modifier = Modifier.height(12.dp))

                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(clusters) { cluster ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("${cluster.intentCount} clientes juntos", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    Text("+${cluster.estimatedDetourSeconds / 60} min", style = MaterialTheme.typography.labelMedium)
                                }
                                Text("A ${cluster.perpendicularDistanceMeters.toInt()}m do seu caminho", style = MaterialTheme.typography.bodyMedium)
                                Spacer(modifier = Modifier.height(8.dp))
                                Button(
                                    onClick = { /* Navegar para o cluster */ },
                                    modifier = Modifier.fillMaxWidth().height(40.dp),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text("Ir até eles")
                                }
                            }
                        }
                    }
                    if (clusters.isEmpty()) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                Text("Ainda não há clientes perto da sua rota.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
