package org.localmesh.router.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.localmesh.router.MainActivity
import org.localmesh.router.R
import org.localmesh.router.bridge.BridgeResult
import org.localmesh.router.bridge.NativeEngineClient
import org.localmesh.router.bridge.PortalProbeResult
import org.localmesh.router.data.RouterPrefsStore
import org.localmesh.router.data.SavedAppSettings
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@Immutable
data class ServiceRuntimeState(
    val isServiceRunning: Boolean = false,
    val isBusy: Boolean = false,
    val lastError: String? = null,
    val lastPortalProbe: PortalProbeResult? = null,
    val lastPortalProbeTimeMs: Long = 0L,
    val keepAliveActive: Boolean = false,
)

/**
 * Foreground resident service hosting both Rust engines (`LocalMesh` + `Soft-Router`),
 * holding Wi-Fi high-perf lock and partial WakeLock against OriginOS `com.vivo.pem` killing,
 * and running a 30s campus portal keep-alive probe loop.
 */
class RouterMeshForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val commandMutex = Mutex()
    private val commandGeneration = AtomicInteger(0)
    @Volatile
    private var stopping = false

    private lateinit var prefsStore: RouterPrefsStore

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var keepAliveJob: Job? = null
    private var networkReloadJob: Job? = null
    private var connectivityManager: ConnectivityManager? = null
    @Volatile
    private var networkCallbackRegistered = false
    @Volatile
    private var lastNetworkHandle: Long? = null

    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val handle = network.networkHandle
            val previous = lastNetworkHandle
            lastNetworkHandle = handle
            if (previous == null || previous == handle) return
            if (stopping || !_runtimeState.value.isServiceRunning) return
            scheduleNetworkChangeReload()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefsStore = RouterPrefsStore(this)
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ensureNotificationChannel()
        registerNetworkCallbackIfNeeded()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START_ALL
        when (action) {
            ACTION_START_ALL -> {
                stopping = false
                val gen = commandGeneration.incrementAndGet()
                val settings = prefsStore.load()
                startForegroundWithNotification(buildNotification(settings, "正在启动引擎…"))
                acquireLocks()
                serviceScope.launch {
                    commandMutex.withLock {
                        if (stopping || commandGeneration.get() != gen) return@withLock
                        startEngines(settings, gen)
                    }
                }
            }
            ACTION_RELOAD_ROUTER -> {
                val gen = commandGeneration.get()
                val settings = prefsStore.load()
                serviceScope.launch {
                    commandMutex.withLock {
                        if (stopping || commandGeneration.get() != gen) return@withLock
                        reloadRouterOnly(settings)
                    }
                }
            }
            ACTION_SET_KEEPALIVE -> {
                val settings = prefsStore.load()
                if (!stopping) {
                    updateKeepAliveLoop(settings)
                }
            }
            ACTION_STOP_ALL -> {
                requestGracefulStop(startId = null)
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15/16 enforces dataSync foreground service runtime limit (6h/24h window).
        requestGracefulStop(startId = startId)
    }

    private fun requestGracefulStop(startId: Int?) {
        stopping = true
        commandGeneration.incrementAndGet()
        keepAliveJob?.cancel()
        keepAliveJob = null
        serviceScope.launch {
            commandMutex.withLock {
                stopAllAndShutdown(startId)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping = true
        commandGeneration.incrementAndGet()
        keepAliveJob?.cancel()
        networkReloadJob?.cancel()
        unregisterNetworkCallbackIfNeeded()
        releaseLocks()
        serviceScope.cancel()
        _runtimeState.update {
            it.copy(isServiceRunning = false, isBusy = false, keepAliveActive = false)
        }
        super.onDestroy()
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (networkCallbackRegistered) return
        val cm = connectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(defaultNetworkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallbackIfNeeded() {
        if (!networkCallbackRegistered) return
        val cm = connectivityManager ?: return
        runCatching {
            cm.unregisterNetworkCallback(defaultNetworkCallback)
        }
        networkCallbackRegistered = false
    }

    private fun scheduleNetworkChangeReload() {
        networkReloadJob?.cancel()
        val gen = commandGeneration.get()
        networkReloadJob = serviceScope.launch {
            delay(NETWORK_RELOAD_DEBOUNCE_MS)
            commandMutex.withLock {
                if (stopping || commandGeneration.get() != gen || !_runtimeState.value.isServiceRunning) {
                    return@withLock
                }
                val settings = prefsStore.load()
                reloadRouterOnly(settings)
                if (settings.portalProbeUrl.isNotBlank()) {
                    try {
                        val probe = NativeEngineClient.probePortal(settings.portalProbeUrl)
                        if (probe is BridgeResult.Ok) {
                            _runtimeState.update {
                                it.copy(
                                    lastPortalProbe = probe.value,
                                    lastPortalProbeTimeMs = System.currentTimeMillis(),
                                )
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                    }
                }
            }
        }
    }

    private suspend fun startEngines(settings: SavedAppSettings, gen: Int) {
        _runtimeState.update { it.copy(isBusy = true, lastError = null) }
        val errors = ArrayList<String>()

        try {
            val meshDataDir = File(filesDir, "mesh_data").apply { mkdirs() }
            val receiveDir = File(getExternalFilesDir(null) ?: filesDir, "LocalMeshReceived").apply { mkdirs() }
            val shareDir = File(cacheDir, "mesh_share").apply { mkdirs() }

            val meshRes = NativeEngineClient.startMesh(
                deviceName = settings.deviceName,
                dataDir = meshDataDir.absolutePath,
                receiveDir = receiveDir.absolutePath,
                shareDir = shareDir.absolutePath,
                quicPort = settings.quicPort,
                discoveryPort = settings.discoveryPort,
                webPort = settings.webPort,
            )
            if (meshRes is BridgeResult.Err) {
                errors.add("组网引擎：${meshRes.message}")
            }

            if (stopping || commandGeneration.get() != gen) {
                NativeEngineClient.stopMesh()
                return
            }

            val routerRes = NativeEngineClient.startRouter(
                settings.toRouterConfigJson(appApkPath = applicationInfo.sourceDir)
            )
            if (routerRes is BridgeResult.Err) {
                errors.add("软路由引擎：${routerRes.message}")
            }

            if (stopping || commandGeneration.get() != gen) {
                NativeEngineClient.stopRouter()
                NativeEngineClient.stopMesh()
                return
            }

            val summaryError = if (errors.isEmpty()) null else errors.joinToString("；")
            val runningAny = errors.size < 2

            _runtimeState.update {
                it.copy(
                    isServiceRunning = runningAny,
                    isBusy = false,
                    lastError = summaryError,
                )
            }

            val statusText = if (summaryError == null) {
                "运行中 · 代理:${settings.proxyPort} PAC:${settings.pacPort} QUIC:${settings.quicPort} Web:${settings.webPort}"
            } else {
                "部分启动 · 代理:${settings.proxyPort} PAC:${settings.pacPort}"
            }
            updateNotification(buildNotification(settings, statusText))

            if (runningAny) {
                updateKeepAliveLoop(settings)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            _runtimeState.update {
                it.copy(isServiceRunning = false, isBusy = false, lastError = e.message ?: "服务启动异常")
            }
        }
    }

    private suspend fun reloadRouterOnly(settings: SavedAppSettings) {
        _runtimeState.update { it.copy(isBusy = true, lastError = null) }
        try {
            val res = NativeEngineClient.startRouter(
                settings.toRouterConfigJson(appApkPath = applicationInfo.sourceDir)
            )
            val err = (res as? BridgeResult.Err)?.message
            _runtimeState.update { it.copy(isBusy = false, lastError = err) }
            if (err == null) {
                val text = "运行中 · 代理:${settings.proxyPort} PAC:${settings.pacPort} QUIC:${settings.quicPort} Web:${settings.webPort}"
                updateNotification(buildNotification(settings, text))
            }
            updateKeepAliveLoop(settings)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            _runtimeState.update { it.copy(isBusy = false, lastError = e.message ?: "热重载代理失败") }
        }
    }

    private fun updateKeepAliveLoop(settings: SavedAppSettings) {
        keepAliveJob?.cancel()
        if (!settings.portalKeepAliveEnabled || settings.portalProbeUrl.isBlank()) {
            _runtimeState.update { it.copy(keepAliveActive = false) }
            return
        }
        _runtimeState.update { it.copy(keepAliveActive = true) }
        keepAliveJob = serviceScope.launch {
            while (isActive) {
                try {
                    val res = NativeEngineClient.probePortal(settings.portalProbeUrl)
                    if (res is BridgeResult.Ok) {
                        _runtimeState.update {
                            it.copy(
                                lastPortalProbe = res.value,
                                lastPortalProbeTimeMs = System.currentTimeMillis(),
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
                delay(PORTAL_INTERVAL_MS)
            }
        }
    }

    private fun stopAllAndShutdown(startId: Int? = null) {
        keepAliveJob?.cancel()
        keepAliveJob = null
        try {
            NativeEngineClient.stopRouter()
            NativeEngineClient.stopMesh()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        } finally {
            releaseLocks()
            _runtimeState.update {
                it.copy(isServiceRunning = false, isBusy = false, keepAliveActive = false)
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            if (startId != null) {
                stopSelf(startId)
            } else {
                stopSelf()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                // Aligned with Android 15/16 dataSync foreground service 6-hour execution budget.
                wakeLock?.acquire(6 * 60 * 60 * 1000L)
            }

            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WIFI_LOCK_TAG)?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (_: SecurityException) {
            // Device policy denied lock acquisition; keep service running best-effort.
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: RuntimeException) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: RuntimeException) {
        }
    }

    private fun startForegroundWithNotification(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(notification: Notification) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(settings: SavedAppSettings, contentText: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, RouterMeshForegroundService::class.java).apply {
            action = ACTION_STOP_ALL
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("LocalMesh Router")
            .setContentText(contentText)
            .setSubText("设备 ${settings.deviceName}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPending)
            .addAction(0, getString(R.string.action_stop_service), stopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "localmesh_router_service"
        private const val NOTIFICATION_ID = 10880
        private const val PORTAL_INTERVAL_MS = 30_000L
        private const val NETWORK_RELOAD_DEBOUNCE_MS = 3_000L
        private const val WAKE_LOCK_TAG = "LocalMeshRouter:ServiceWakeLock"
        private const val WIFI_LOCK_TAG = "LocalMeshRouter:ServiceWifiLock"

        const val ACTION_START_ALL = "org.localmesh.router.action.START_ALL"
        const val ACTION_STOP_ALL = "org.localmesh.router.action.STOP_ALL"
        const val ACTION_RELOAD_ROUTER = "org.localmesh.router.action.RELOAD_ROUTER"
        const val ACTION_SET_KEEPALIVE = "org.localmesh.router.action.SET_KEEPALIVE"

        private val _runtimeState = MutableStateFlow(ServiceRuntimeState())
        val runtimeState: StateFlow<ServiceRuntimeState> = _runtimeState.asStateFlow()

        fun startAll(context: Context) {
            val intent = Intent(context, RouterMeshForegroundService::class.java).apply {
                action = ACTION_START_ALL
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopAll(context: Context) {
            val intent = Intent(context, RouterMeshForegroundService::class.java).apply {
                action = ACTION_STOP_ALL
            }
            context.startService(intent)
        }

        fun reloadRouter(context: Context) {
            val intent = Intent(context, RouterMeshForegroundService::class.java).apply {
                action = ACTION_RELOAD_ROUTER
            }
            context.startService(intent)
        }

        fun refreshKeepAlive(context: Context) {
            val intent = Intent(context, RouterMeshForegroundService::class.java).apply {
                action = ACTION_SET_KEEPALIVE
            }
            context.startService(intent)
        }
    }
}
