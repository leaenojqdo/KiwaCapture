package io.github.leaenojqdo.kiwacapture.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import io.github.leaenojqdo.kiwacapture.KiwaCaptureApp
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.notifications.RecordingNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * User-started foreground service hosting the single Go engine instance via [EngineCoordinator].
 * Honest specialUse declaration with persistent notification and explicit Stop action.
 */
class RecordingForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        RecordingNotificationManager.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val coordinator = (application as KiwaCaptureApp).engineCoordinator
        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    RecordingNotificationManager.updateServiceNotification(
                        context = this@RecordingForegroundService,
                        monitoringCount = 0,
                        recordingCount = 0,
                        isStopping = true
                    )
                    coordinator.stopEngine()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            else -> {
                if (!enterForegroundSafely(coordinator)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch {
                    val startResult = coordinator.startEngine()
                    if (startResult.isFailure) {
                        val hint = startResult.exceptionOrNull()?.message
                            ?: getString(R.string.engine_error)
                        RecordingNotificationManager.postAlert(
                            this@RecordingForegroundService,
                            getString(R.string.engine_unavailable),
                            hint
                        )
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                return START_STICKY
            }
        }
    }

    private fun enterForegroundSafely(coordinator: EngineCoordinator): Boolean {
        val snap = coordinator.state.value
        val notification = RecordingNotificationManager.buildServiceNotification(
            context = this,
            monitoringCount = snap.runtimeChannels.size,
            recordingCount = 0,
            isStopping = false
        )
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    RecordingNotificationManager.SERVICE_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(
                    RecordingNotificationManager.SERVICE_NOTIFICATION_ID,
                    notification
                )
            }
            true
        } catch (ex: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ex is ForegroundServiceStartNotAllowedException) {
                RecordingNotificationManager.postAlert(
                    this,
                    getString(R.string.app_name),
                    "Android impidió iniciar el servicio desde segundo plano. Abre KiwaCapture para reanudar."
                )
            }
            false
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "io.github.leaenojqdo.kiwacapture.action.START"
        const val ACTION_STOP = "io.github.leaenojqdo.kiwacapture.action.STOP"

        fun startService(context: Context): Result<Unit> {
            return runCatching {
                val intent = Intent(context, RecordingForegroundService::class.java).apply {
                    action = ACTION_START
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
