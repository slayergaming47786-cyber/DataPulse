package com.datapulse.monitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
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
    val activeDataSimLabel: String,
    val isOsPerSimAvailable: Boolean
) {
    val totalRxBytes: Long get() = mobile.rxBytes + wifi.rxBytes
    val totalTxBytes: Long get() = mobile.txBytes + wifi.txBytes
    val totalBytes: Long get() = mobile.totalBytes + wifi.totalBytes
}

class DataUsageRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("datapulse_prefs", Context.MODE_PRIVATE)
    private val db = SimUsageDatabase.getInstance(appContext)

    fun hasUsageStatsPermission(): Boolean {
        val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    @Suppress("DEPRECATION")
    fun queryNetworkUsage(
        networkType: Int,
        startMs: Long,
        endMs: Long,
        subscriberIdOverride: String? = null
    ): TrafficCounters {
        if (!hasUsageStatsPermission()) return TrafficCounters(0L, 0L)
        val nsm = appContext.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        return try {
            val subscriberId: String? = subscriberIdOverride
                ?: if (networkType == ConnectivityManager.TYPE_WIFI) "" else null
            val bucket = nsm.querySummaryForDevice(networkType, subscriberId, startMs, endMs)
            TrafficCounters(
                rxBytes = bucket?.rxBytes ?: 0L,
                txBytes = bucket?.txBytes ?: 0L
            )
        } catch (_: Exception) {
            if (subscriberIdOverride != null) return TrafficCounters(0L, 0L)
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

    @SuppressLint("MissingPermission", "HardwareIds")
    @Suppress("DEPRECATION")
    private fun tryQueryPerSimFromOs(
        slots: List<SimSlotInfo>,
        startMs: Long,
        endMs: Long
    ): Map<Int, SimUsageSummary>? {
        if (!hasUsageStatsPermission() || !hasPhoneStatePermission() || slots.isEmpty()) return null
        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return null

        val result = mutableMapOf<Int, SimUsageSummary>()
        for (slot in slots) {
            val subIdStr = try {
                tm.createForSubscriptionId(slot.subId).subscriberId
            } catch (_: SecurityException) {
                return null
            } catch (_: Exception) {
                return null
            }
            if (subIdStr.isNullOrBlank()) return null

            val counters = queryNetworkUsage(
                ConnectivityManager.TYPE_MOBILE,
                startMs,
                endMs,
                subscriberIdOverride = subIdStr
            )
            result[slot.slotIndex] = SimUsageSummary(
                slotIndex = slot.slotIndex,
                carrierName = slot.carrierName,
                rxBytes = counters.rxBytes,
                txBytes = counters.txBytes
            )
        }
        return result
    }

    fun getSimSlots(): List<SimSlotInfo> {
        if (!hasPhoneStatePermission()) return emptyList()
        val subManager =
            appContext.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
                ?: return emptyList()
        val activeDataSubId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val activeId = SubscriptionManager.getActiveDataSubscriptionId()
            if (activeId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                activeId
            } else {
                SubscriptionManager.getDefaultDataSubscriptionId()
            }
        } else {
            SubscriptionManager.getDefaultDataSubscriptionId()
        }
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
                    isDefaultData = info.subscriptionId == activeDataSubId
                )
            }.sortedBy { it.slotIndex }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    /**
     * Records mobile data delta using monotonic kernel TrafficStats counters since the last
     * checkpoint and attributes it to the active data SIM.
     */
    fun recordActiveSimDelta() {
        synchronized(syncLock) {
            val currentRx = TrafficStats.getMobileRxBytes()
            val currentTx = TrafficStats.getMobileTxBytes()
            if (currentRx == TrafficStats.UNSUPPORTED.toLong() ||
                currentTx == TrafficStats.UNSUPPORTED.toLong() ||
                currentRx < 0L ||
                currentTx < 0L
            ) {
                return
            }

            val initialized = prefs.getBoolean(KEY_TRAFFIC_INIT, false)
            if (!initialized) {
                prefs.edit()
                    .putBoolean(KEY_TRAFFIC_INIT, true)
                    .putLong(KEY_LAST_MOBILE_RX, currentRx)
                    .putLong(KEY_LAST_MOBILE_TX, currentTx)
                    .apply()
                return
            }

            val prevRx = prefs.getLong(KEY_LAST_MOBILE_RX, currentRx)
            val prevTx = prefs.getLong(KEY_LAST_MOBILE_TX, currentTx)

            val deltaRx = if (currentRx >= prevRx) currentRx - prevRx else currentRx
            val deltaTx = if (currentTx >= prevTx) currentTx - prevTx else currentTx

            if (deltaRx > 0L || deltaTx > 0L) {
                val now = System.currentTimeMillis()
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
                    rxBytes = deltaRx,
                    txBytes = deltaTx
                )
            }

            prefs.edit()
                .putLong(KEY_LAST_MOBILE_RX, currentRx)
                .putLong(KEY_LAST_MOBILE_TX, currentTx)
                .apply()
        }
    }

    @Suppress("DEPRECATION")
    fun loadSnapshot(startMs: Long, endMs: Long): DataUsageSnapshot {
        recordActiveSimDelta()
        val mobile = queryNetworkUsage(ConnectivityManager.TYPE_MOBILE, startMs, endMs)
        val wifi = queryNetworkUsage(ConnectivityManager.TYPE_WIFI, startMs, endMs)
        val slots = getSimSlots()

        val osPerSim = tryQueryPerSimFromOs(slots, startMs, endMs)
        val simUsage: Map<Int, SimUsageSummary>
        val osAvailable: Boolean

        if (osPerSim != null) {
            simUsage = osPerSim
            osAvailable = true
        } else if (slots.size == 1 && mobile.totalBytes > 0L) {
            // Single-SIM device: 100% of historical mobile data belongs to this SIM.
            val onlySlot = slots.first()
            simUsage = mapOf(
                onlySlot.slotIndex to SimUsageSummary(
                    slotIndex = onlySlot.slotIndex,
                    carrierName = onlySlot.carrierName,
                    rxBytes = mobile.rxBytes,
                    txBytes = mobile.txBytes
                )
            )
            osAvailable = true
        } else {
            simUsage = db.queryByRange(startMs, endMs)
            osAvailable = false
        }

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
            activeDataSimLabel = activeLabel,
            isOsPerSimAvailable = osAvailable
        )
    }

    companion object {
        private val syncLock = Any()
        private const val KEY_TRAFFIC_INIT = "traffic_stats_initialized"
        private const val KEY_LAST_MOBILE_RX = "last_mobile_rx_bytes"
        private const val KEY_LAST_MOBILE_TX = "last_mobile_tx_bytes"
    }
}
