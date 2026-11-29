package com.datapulse.monitor

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

data class TrafficCounters(
    val rxBytes: Long,
    val txBytes: Long
) {
    val totalBytes: Long get() = rxBytes + txBytes
}

data class SimSlotInfo(
    val slotIndex: Int,
    val subId: Int,
    val carrierName: String,
    val isDefaultData: Boolean
)

data class DataUsageSnapshot(
    val mobile: TrafficCounters,
    val wifi: TrafficCounters,
    val simSlots: List<SimSlotInfo>,
    val simUsageBySlot: Map<Int, SimUsageSummary>,
    val activeDataSimLabel: String
) {
    val totalRxBytes: Long get() = mobile.rxBytes + wifi.rxBytes
    val totalTxBytes: Long get() = mobile.txBytes + wifi.txBytes
    val totalBytes: Long get() = mobile.totalBytes + wifi.totalBytes
}

class DataUsageRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("datapulse_prefs", Context.MODE_PRIVATE)
    private val db = SimUsageDatabase(context)

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    @Suppress("DEPRECATION")
    fun queryNetworkUsage(networkType: Int, startMs: Long, endMs: Long): TrafficCounters {
        if (!hasUsageStatsPermission()) return TrafficCounters(0L, 0L)
        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        return try {
            val subscriberId: String? = if (networkType == ConnectivityManager.TYPE_WIFI) "" else null
            val bucket = nsm.querySummaryForDevice(networkType, subscriberId, startMs, endMs)
            TrafficCounters(
                rxBytes = bucket?.rxBytes ?: 0L,
                txBytes = bucket?.txBytes ?: 0L
            )
        } catch (_: Exception) {
            try {
                val bucket = nsm.querySummaryForDevice(networkType, null, startMs, endMs)
                TrafficCounters(
                    rxBytes = bucket?.rxBytes ?: 0L,
                    txBytes = bucket?.txBytes ?: 0L
                )
            } catch (_: Exception) {
                TrafficCounters(0L, 0L)
            }
        }
    }

    fun getSimSlots(): List<SimSlotInfo> {
        if (!hasPhoneStatePermission()) return emptyList()
        val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            ?: return emptyList()
        val defaultDataSubId = SubscriptionManager.getDefaultDataSubscriptionId()
        return try {
            val activeList = subManager.activeSubscriptionInfoList.orEmpty()
            activeList.map { info ->
                val rawName = info.carrierName?.toString()?.trim()
                    ?.ifEmpty { info.displayName?.toString()?.trim() }
                    ?: "SIM ${info.simSlotIndex + 1}"
                SimSlotInfo(
                    slotIndex = info.simSlotIndex,
                    subId = info.subscriptionId,
                    carrierName = rawName,
                    isDefaultData = info.subscriptionId == defaultDataSubId
                )
            }.sortedBy { it.slotIndex }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    /**
     * Records mobile data delta since the last checkpoint and attributes it to the active data SIM.
     * Safe to call repeatedly from UI refresh and periodic WorkManager worker.
     */
    @Suppress("DEPRECATION")
    fun recordActiveSimDelta() {
        synchronized(syncLock) {
            if (!hasUsageStatsPermission()) return
            val now = System.currentTimeMillis()
            val lastCheck = prefs.getLong("last_sim_checkpoint_ms", 0L)
            if (lastCheck == 0L || now <= lastCheck) {
                prefs.edit().putLong("last_sim_checkpoint_ms", now).apply()
                return
            }

            val delta = queryNetworkUsage(ConnectivityManager.TYPE_MOBILE, lastCheck, now)
            if (delta.totalBytes > 0L) {
                val slots = getSimSlots()
                val activeSim = slots.firstOrNull { it.isDefaultData } ?: slots.firstOrNull()
                val slotIndex = activeSim?.slotIndex ?: 0
                val subId = activeSim?.subId ?: -1
                val carrier = activeSim?.carrierName ?: "SIM ${slotIndex + 1}"
                db.insertDelta(
                    timestampMs = now,
                    slotIndex = slotIndex,
                    subId = subId,
                    carrierName = carrier,
                    rxBytes = delta.rxBytes,
                    txBytes = delta.txBytes
                )
            }
            prefs.edit().putLong("last_sim_checkpoint_ms", now).apply()
        }
    }

    @Suppress("DEPRECATION")
    fun loadSnapshot(startMs: Long, endMs: Long): DataUsageSnapshot {
        recordActiveSimDelta()
        val mobile = queryNetworkUsage(ConnectivityManager.TYPE_MOBILE, startMs, endMs)
        val wifi = queryNetworkUsage(ConnectivityManager.TYPE_WIFI, startMs, endMs)
        val slots = getSimSlots()
        val simUsage = db.queryByRange(startMs, endMs)
        val activeSim = slots.firstOrNull { it.isDefaultData }
        val activeLabel = if (activeSim != null) {
            "SIM ${activeSim.slotIndex + 1} (${activeSim.carrierName})"
        } else if (slots.isNotEmpty()) {
            "SIM ${slots.first().slotIndex + 1}"
        } else {
            "Not detected"
        }
        return DataUsageSnapshot(
            mobile = mobile,
            wifi = wifi,
            simSlots = slots,
            simUsageBySlot = simUsage,
            activeDataSimLabel = activeLabel
        )
    }

    companion object {
        private val syncLock = Any()
    }
}
