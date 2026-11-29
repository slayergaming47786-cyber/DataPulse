package com.datapulse.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.FileInputStream
import java.util.Collections

class DataCutoffVpnService : VpnService() {

    private val lock = Any()
    @Volatile
    private var tunInterface: ParcelFileDescriptor? = null
    private var drainThread: Thread? = null
    @Volatile
    private var isRunning = false
    @Volatile
    private var blockMode: CutoffBlockMode = CutoffBlockMode.ALL_INTERNET

    private val activeWifiNetworks: MutableSet<Network> =
        Collections.synchronizedSet(mutableSetOf())
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RESUME_DATA -> {
                resumeAndStop()
                return START_NOT_STICKY
            }
            else -> {
                val config = CutoffPreferences(this).load()
                if (intent == null && !config.cutoffActive) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                blockMode = config.blockMode
                CutoffPreferences(this).setCutoffActive(true)
                isRunning = true

                ensureNotificationChannel()
                startForeground(NOTIFICATION_ID, buildNotification())
                registerWifiWatcher()
                syncTunnelState()
                notifyUiStateChanged()
                return START_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep the 0 KB cut-off firewall running even if the user swipes the app from Recents.
        if (CutoffPreferences(this).load().cutoffActive) {
            CutoffScheduler.scheduleImmediateRestart(this, 500L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onRevoke() {
        resumeAndStop()
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterWifiWatcher()
        closeTunnel()
        super.onDestroy()
    }

    private fun resumeAndStop() {
        isRunning = false
        CutoffPreferences(this).setCutoffActive(false)
        unregisterWifiWatcher()
        closeTunnel()
        notifyUiStateChanged()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun registerWifiWatcher() {
        if (wifiCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        activeWifiNetworks.clear()
        @Suppress("DEPRECATION")
        cm.allNetworks.forEach { network ->
            val caps = cm.getNetworkCapabilities(network)
            if (caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                activeWifiNetworks.add(network)
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                activeWifiNetworks.add(network)
                if (isRunning && blockMode == CutoffBlockMode.MOBILE_ONLY) {
                    syncTunnelState()
                    updateNotification()
                }
            }

            override fun onLost(network: Network) {
                activeWifiNetworks.remove(network)
                if (isRunning && blockMode == CutoffBlockMode.MOBILE_ONLY) {
                    syncTunnelState()
                    updateNotification()
                }
            }
        }

        wifiCallback = callback
        cm.registerNetworkCallback(request, callback)
    }

    private fun unregisterWifiWatcher() {
        val cb = wifiCallback ?: return
        wifiCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        runCatching { cm.unregisterNetworkCallback(cb) }
        activeWifiNetworks.clear()
    }

    private fun shouldBlockCurrently(): Boolean {
        if (!isRunning) return false
        return when (blockMode) {
            CutoffBlockMode.ALL_INTERNET -> true
            CutoffBlockMode.MOBILE_ONLY -> activeWifiNetworks.isEmpty()
        }
    }

    private fun syncTunnelState() {
        if (shouldBlockCurrently()) {
            openTunnelIfNeeded()
        } else {
            closeTunnel()
        }
    }

    private fun openTunnelIfNeeded() {
        synchronized(lock) {
            if (tunInterface != null) return
            val builder = Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(1500)
                .addAddress("10.254.254.1", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("10.254.254.2")
                .addAddress("fd00:dead:beef::1", 128)
                .addRoute("::", 0)
                .addDnsServer("fd00:dead:beef::2")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }

            val pfd = builder.establish()
            if (pfd == null) {
                resumeAndStop()
                return
            }
            // Sever all underlying physical networks so existing/background sockets cannot leak 1 byte.
            runCatching { setUnderlyingNetworks(emptyArray()) }
            tunInterface = pfd

            val thread = Thread {
                val buffer = ByteArray(32767)
                runCatching {
                    FileInputStream(pfd.fileDescriptor).use { input ->
                        while (isRunning && tunInterface === pfd) {
                            val read = input.read(buffer)
                            if (read < 0) break
                        }
                    }
                }
            }.apply {
                name = "datapulse-vpn-sinkhole"
                isDaemon = true
                start()
            }
            drainThread = thread
        }
    }

    private fun closeTunnel() {
        synchronized(lock) {
            val pfd = tunInterface
            tunInterface = null
            runCatching { pfd?.close() }
            drainThread?.interrupt()
            drainThread = null
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.cutoff_notif_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.cutoff_notif_channel_desc)
            setShowBadge(true)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resumeIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DataCutoffVpnService::class.java).apply {
                action = ACTION_RESUME_DATA
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (blockMode == CutoffBlockMode.ALL_INTERNET) {
            getString(R.string.cutoff_notif_title_all)
        } else {
            getString(R.string.cutoff_notif_title_mobile)
        }

        val text = if (blockMode == CutoffBlockMode.MOBILE_ONLY && activeWifiNetworks.isNotEmpty()) {
            getString(R.string.cutoff_notif_body_wifi_bypass)
        } else {
            getString(R.string.cutoff_notif_body_blocked)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_cutoff)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, getString(R.string.cutoff_resume_btn), resumeIntent)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun notifyUiStateChanged() {
        sendBroadcast(Intent(ACTION_CUTOFF_STATE_CHANGED).setPackage(packageName))
    }

    companion object {
        const val ACTION_START_CUTOFF = "com.datapulse.monitor.ACTION_START_CUTOFF"
        const val ACTION_RESUME_DATA = "com.datapulse.monitor.ACTION_RESUME_DATA"
        const val ACTION_CUTOFF_STATE_CHANGED = "com.datapulse.monitor.ACTION_CUTOFF_STATE_CHANGED"

        private const val CHANNEL_ID = "datapulse_cutoff_channel"
        private const val NOTIFICATION_ID = 7001

        fun startCutoffNow(context: Context) {
            val appContext = context.applicationContext
            CutoffPreferences(appContext).setCutoffActive(true)
            val intent = Intent(appContext, DataCutoffVpnService::class.java).apply {
                action = ACTION_START_CUTOFF
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun resumeDataNow(context: Context) {
            val appContext = context.applicationContext
            CutoffPreferences(appContext).setCutoffActive(false)
            val intent = Intent(appContext, DataCutoffVpnService::class.java).apply {
                action = ACTION_RESUME_DATA
            }
            appContext.startService(intent)
        }
    }
}
