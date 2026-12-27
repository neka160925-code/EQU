package com.example.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "NetworkConnectivityMon"

enum class NetworkTransportKind(val labelEs: String) {
    WIFI("Wi-Fi"),
    CELLULAR("Datos móviles (4G/5G)"),
    ETHERNET("Ethernet"),
    VPN("VPN"),
    OTHER("Red activa"),
    NONE("Sin red")
}

data class NetworkConnectivitySnapshot(
    val isOnline: Boolean = false,
    val transport: NetworkTransportKind = NetworkTransportKind.NONE,
    val hasInternetCapability: Boolean = false,
    val isValidated: Boolean = false,
    val isCaptivePortal: Boolean = false,
    val isMetered: Boolean = false,
    val statusDetailEs: String = "Comprobando red...",
    val updatedAtMs: Long = 0L
)

enum class AiNetworkStatus(val shortLabelEs: String) {
    IDLE("Listo"),
    ONLINE_OK("IA Online OK"),
    STRICT_OFFLINE("Modo Offline Estricto"),
    NO_INTERNET("Sin internet"),
    TIMEOUT("Timeout de red móvil"),
    DNS_OR_SOCKET_ERROR("Error DNS / Red"),
    AUTH_ERROR("Error de autenticación"),
    QUOTA_OR_RATE_LIMIT("Límite de cuota (429)"),
    MODEL_NOT_FOUND("Modelo no disponible (404)"),
    API_ERROR("Error de API"),
    BACKEND_NOT_CONFIGURED("IA sin configurar")
}

data class AiNetworkDiagnostic(
    val status: AiNetworkStatus = AiNetworkStatus.IDLE,
    val httpCode: Int? = null,
    val summaryEs: String = "IA Online lista para canciones nuevas",
    val detailMessage: String? = null,
    val updatedAtMs: Long = 0L
) {
    val isFailure: Boolean
        get() = status != AiNetworkStatus.IDLE &&
            status != AiNetworkStatus.ONLINE_OK &&
            status != AiNetworkStatus.STRICT_OFFLINE
}

/**
 * Reactive Android connectivity monitor built on [ConnectivityManager.registerDefaultNetworkCallback].
 *
 * Fixes the 4G/VoLTE cellular false-offline trap:
 * - Does not depend on a one-shot startup check.
 * - Listens to Wi-Fi <-> Cellular (4G/VoLTE/5G) transitions in real time.
 * - Does NOT hard-block cellular data when `NET_CAPABILITY_VALIDATED` is temporarily false
 *   during carrier handoffs, IMS/VoLTE APNs, or IPv6 carrier NAT, as long as
 *   `NET_CAPABILITY_INTERNET` is present and the link is neither suspended nor a captive portal.
 */
class NetworkConnectivityMonitor(private val context: Context) {
    private val lock = Any()
    private var registered = false

    private val _connectivityState = MutableStateFlow(readCurrentSnapshotSafe())
    val connectivityState: StateFlow<NetworkConnectivitySnapshot> = _connectivityState.asStateFlow()

    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            updateFromSystem("onAvailable")
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val evaluated = evaluateCapabilities(
                hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                isCaptivePortal = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                isNotSuspended = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
                } else {
                    true
                },
                isMetered = !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                transport = resolveTransportKind(networkCapabilities)
            )
            _connectivityState.value = evaluated
            Log.d(
                TAG,
                "onCapabilitiesChanged -> online=${evaluated.isOnline}, transport=${evaluated.transport}, validated=${evaluated.isValidated}"
            )
        }

        override fun onLost(network: Network) {
            // During Wi-Fi -> 4G/VoLTE handoff, onLost fires for the old network while cellular may
            // already be active; always re-query active/all networks rather than blindly setting offline.
            updateFromSystem("onLost")
        }

        override fun onUnavailable() {
            updateFromSystem("onUnavailable")
        }
    }

    fun start() {
        synchronized(lock) {
            if (registered) {
                refreshNow()
                return
            }
            try {
                val cm = context.getSystemService(ConnectivityManager::class.java)
                if (cm != null) {
                    cm.registerDefaultNetworkCallback(defaultNetworkCallback)
                    registered = true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to register default NetworkCallback; falling back to on-demand reads", t)
            }
            refreshNow()
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!registered) return
            try {
                val cm = context.getSystemService(ConnectivityManager::class.java)
                cm?.unregisterNetworkCallback(defaultNetworkCallback)
            } catch (t: Throwable) {
                Log.w(TAG, "Error unregistering NetworkCallback", t)
            } finally {
                registered = false
            }
        }
    }

    fun refreshNow(): NetworkConnectivitySnapshot {
        val snap = readCurrentSnapshotSafe()
        _connectivityState.value = snap
        return snap
    }

    private fun updateFromSystem(trigger: String) {
        val snap = readCurrentSnapshotSafe()
        _connectivityState.value = snap
        Log.d(
            TAG,
            "$trigger -> online=${snap.isOnline}, transport=${snap.transport}, validated=${snap.isValidated}, detail=${snap.statusDetailEs}"
        )
    }

    private fun readCurrentSnapshotSafe(): NetworkConnectivitySnapshot {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java)
                ?: return offlineSnapshot("Servicio de red no disponible")

            val activeNet = cm.activeNetwork
            val activeCaps = activeNet?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps != null) {
                val primary = snapshotFromCapabilities(activeCaps)
                if (primary.isOnline) return primary
            }

            // During Wi-Fi -> 4G/VoLTE transitions, activeNetwork can briefly lag behind an already-up
            // cellular interface. Scan known networks for any usable internet transport.
            @Suppress("DEPRECATION")
            val candidateSnapshots = cm.allNetworks.mapNotNull { net ->
                cm.getNetworkCapabilities(net)?.let { snapshotFromCapabilities(it) }
            }
            val bestOnline = candidateSnapshots
                .filter { it.isOnline }
                .sortedWith(
                    compareByDescending<NetworkConnectivitySnapshot> { it.isValidated }
                        .thenByDescending { it.transport == NetworkTransportKind.WIFI }
                        .thenByDescending { it.transport == NetworkTransportKind.CELLULAR }
                )
                .firstOrNull()

            bestOnline
                ?: activeCaps?.let { snapshotFromCapabilities(it) }
                ?: offlineSnapshot("Sin interfaz de red activa")
        } catch (t: Throwable) {
            Log.w(TAG, "Connectivity inspection failed", t)
            offlineSnapshot("No se pudo leer el estado de red (${t.javaClass.simpleName})")
        }
    }

    private fun snapshotFromCapabilities(caps: NetworkCapabilities): NetworkConnectivitySnapshot {
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val isCaptivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        val isNotSuspended = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        } else {
            true
        }
        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val transport = resolveTransportKind(caps)

        return evaluateCapabilities(
            hasInternet = hasInternet,
            isValidated = isValidated,
            isCaptivePortal = isCaptivePortal,
            isNotSuspended = isNotSuspended,
            isMetered = isMetered,
            transport = transport
        )
    }

    private fun resolveTransportKind(caps: NetworkCapabilities): NetworkTransportKind = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransportKind.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransportKind.CELLULAR
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransportKind.ETHERNET
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkTransportKind.VPN
        else -> NetworkTransportKind.OTHER
    }

    private fun offlineSnapshot(detail: String): NetworkConnectivitySnapshot =
        NetworkConnectivitySnapshot(
            isOnline = false,
            transport = NetworkTransportKind.NONE,
            hasInternetCapability = false,
            isValidated = false,
            isCaptivePortal = false,
            isMetered = false,
            statusDetailEs = detail,
            updatedAtMs = System.currentTimeMillis()
        )

    companion object {
        /**
         * Pure decision rule for unit testing and consistent cellular/Wi-Fi handling.
         *
         * Key guarantee for 4G/VoLTE:
         * When [hasInternet] is true, [isCaptivePortal] is false, [isNotSuspended] is true, and
         * a valid transport (Cellular/Wi-Fi/Ethernet/VPN) is present, [isOnline] is TRUE even if
         * Android's background `NET_CAPABILITY_VALIDATED` probe has not completed yet.
         */
        fun evaluateCapabilities(
            hasInternet: Boolean,
            isValidated: Boolean,
            isCaptivePortal: Boolean,
            isNotSuspended: Boolean,
            isMetered: Boolean,
            transport: NetworkTransportKind,
            nowMs: Long = System.currentTimeMillis()
        ): NetworkConnectivitySnapshot {
            val hasUsableTransport = transport != NetworkTransportKind.NONE
            val usableOnline = hasInternet &&
                hasUsableTransport &&
                !isCaptivePortal &&
                isNotSuspended

            val detail = when {
                !hasUsableTransport || !hasInternet -> "Sin conexión a internet"
                isCaptivePortal -> "${transport.labelEs} requiere inicio de sesión (portal cautivo)"
                !isNotSuspended -> "${transport.labelEs} temporalmente suspendidos"
                isValidated -> "${transport.labelEs} · Conexión validada"
                transport == NetworkTransportKind.CELLULAR ->
                    "${transport.labelEs} · Lista para IA Online (validación OS pendiente)"
                else -> "${transport.labelEs} · Lista para consultas online"
            }

            return NetworkConnectivitySnapshot(
                isOnline = usableOnline,
                transport = if (hasUsableTransport) transport else NetworkTransportKind.NONE,
                hasInternetCapability = hasInternet,
                isValidated = isValidated,
                isCaptivePortal = isCaptivePortal,
                isMetered = isMetered,
                statusDetailEs = detail,
                updatedAtMs = nowMs
            )
        }
    }
}
