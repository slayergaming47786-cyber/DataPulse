package com.datapulse.monitor

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.datapulse.monitor.databinding.ActivityMainBinding
import com.google.android.material.datepicker.MaterialDatePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MainActivity : AppCompatActivity() {

    private enum class RangeMode { TODAY, MONTHLY, CUSTOM }

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: DataUsageRepository

    private var currentMode: RangeMode = RangeMode.TODAY
    private var customStartMs: Long = 0L
    private var customEndMs: Long = 0L

    private val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

    private val phonePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updatePermissionBanners()
        refreshStats()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = DataUsageRepository(this)
        SimUsageWorker.schedule(this)

        val (startToday, endNow) = todayRange()
        customStartMs = startToday
        customEndMs = endNow

        setupListeners()
        updatePermissionBanners()
        refreshStats()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionBanners()
        refreshStats()
    }

    private fun setupListeners() {
        binding.btnGrantUsage.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        binding.btnGrantPhone.setOnClickListener {
            phonePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
        }

        binding.btnRefresh.setOnClickListener {
            refreshStats()
        }

        binding.toggleRangeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            when (checkedId) {
                R.id.btnTabToday -> {
                    currentMode = RangeMode.TODAY
                    refreshStats()
                }
                R.id.btnTabMonthly -> {
                    currentMode = RangeMode.MONTHLY
                    refreshStats()
                }
                R.id.btnTabCustom -> {
                    openCustomDatePicker()
                }
            }
        }

        binding.btnTabCustom.setOnClickListener {
            if (currentMode == RangeMode.CUSTOM) {
                openCustomDatePicker()
            }
        }
    }

    private fun openCustomDatePicker() {
        val picker = MaterialDatePicker.Builder.dateRangePicker()
            .setTitleText(getString(R.string.pick_date_range))
            .build()

        picker.addOnPositiveButtonClickListener { selection ->
            val utcStart = selection.first ?: return@addOnPositiveButtonClickListener
            val utcEnd = selection.second ?: utcStart
            customStartMs = utcDayToLocalStart(utcStart)
            customEndMs = utcDayToLocalEnd(utcEnd)
            currentMode = RangeMode.CUSTOM
            refreshStats()
        }

        picker.addOnNegativeButtonClickListener {
            restorePreviousToggle()
        }
        picker.addOnCancelListener {
            restorePreviousToggle()
        }

        picker.show(supportFragmentManager, "custom_date_range_picker")
    }

    private fun restorePreviousToggle() {
        when (currentMode) {
            RangeMode.TODAY -> binding.toggleRangeGroup.check(R.id.btnTabToday)
            RangeMode.MONTHLY -> binding.toggleRangeGroup.check(R.id.btnTabMonthly)
            RangeMode.CUSTOM -> binding.toggleRangeGroup.check(R.id.btnTabCustom)
        }
    }

    private fun updatePermissionBanners() {
        binding.cardUsagePermission.visibility =
            if (repo.hasUsageStatsPermission()) View.GONE else View.VISIBLE
        binding.cardPhonePermission.visibility =
            if (repo.hasPhoneStatePermission()) View.GONE else View.VISIBLE
    }

    private fun refreshStats() {
        val (startMs, endMs, label) = when (currentMode) {
            RangeMode.TODAY -> {
                val (s, e) = todayRange()
                Triple(s, e, "Today • ${dateFormat.format(Date(s))}")
            }
            RangeMode.MONTHLY -> {
                val (s, e) = monthlyRange()
                val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
                Triple(s, e, "This Month • ${monthFmt.format(Date(s))}")
            }
            RangeMode.CUSTOM -> {
                Triple(
                    customStartMs,
                    customEndMs,
                    "${dateFormat.format(Date(customStartMs))} – ${dateFormat.format(Date(customEndMs))}"
                )
            }
        }

        binding.tvDateRangeSubtitle.text = label

        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                repo.loadSnapshot(startMs, endMs)
            }
            renderSnapshot(snapshot)
        }
    }

    private fun renderSnapshot(snapshot: DataUsageSnapshot) {
        val total = snapshot.totalBytes
        val mobile = snapshot.mobile.totalBytes
        val wifi = snapshot.wifi.totalBytes

        binding.tvTotalUsage.text = ByteFormatter.format(total)
        binding.tvTotalRxTx.text =
            "Download: ${ByteFormatter.format(snapshot.totalRxBytes)}  •  Upload: ${ByteFormatter.format(snapshot.totalTxBytes)}"

        val mobilePct = if (total > 0L) ((mobile * 100.0) / total).toInt().coerceIn(0, 100) else 0
        val wifiPct = if (total > 0L) (100 - mobilePct) else 0
        binding.progressMobileVsWifi.progress = if (total > 0L) mobilePct else 0
        binding.tvMobileShareLabel.text = "Mobile $mobilePct%"
        binding.tvWifiShareLabel.text = "Wi-Fi $wifiPct%"

        binding.tvMobileUsage.text = ByteFormatter.format(mobile)
        binding.tvMobileRxTx.text =
            "↓ ${ByteFormatter.format(snapshot.mobile.rxBytes)}  ↑ ${ByteFormatter.format(snapshot.mobile.txBytes)}"

        binding.tvWifiUsage.text = ByteFormatter.format(wifi)
        binding.tvWifiRxTx.text =
            "↓ ${ByteFormatter.format(snapshot.wifi.rxBytes)}  ↑ ${ByteFormatter.format(snapshot.wifi.txBytes)}"

        binding.tvActiveSimBadge.text = "Active: ${snapshot.activeDataSimLabel}"

        val slot0Info = snapshot.simSlots.firstOrNull { it.slotIndex == 0 }
        val slot1Info = snapshot.simSlots.firstOrNull { it.slotIndex == 1 }
        val sim1Stats = snapshot.simUsageBySlot[0]
        val sim2Stats = snapshot.simUsageBySlot[1]

        val sim1Bytes = sim1Stats?.totalBytes ?: 0L
        val sim2Bytes = sim2Stats?.totalBytes ?: 0L
        val trackedSimTotal = sim1Bytes + sim2Bytes

        val sim1Carrier = slot0Info?.carrierName ?: sim1Stats?.carrierName
        val sim2Carrier = slot1Info?.carrierName ?: sim2Stats?.carrierName

        binding.tvSim1Name.text = if (sim1Carrier != null) "SIM 1 • $sim1Carrier" else "SIM 1"
        binding.tvSim1Usage.text = ByteFormatter.format(sim1Bytes)
        binding.tvSim1RxTx.text =
            "↓ ${ByteFormatter.format(sim1Stats?.rxBytes ?: 0L)}  ↑ ${ByteFormatter.format(sim1Stats?.txBytes ?: 0L)}"
        binding.progressSim1.progress =
            if (trackedSimTotal > 0L) ((sim1Bytes * 100.0) / trackedSimTotal).toInt().coerceIn(0, 100) else 0

        binding.tvSim2Name.text = if (sim2Carrier != null) "SIM 2 • $sim2Carrier" else "SIM 2"
        binding.tvSim2Usage.text = ByteFormatter.format(sim2Bytes)
        binding.tvSim2RxTx.text =
            "↓ ${ByteFormatter.format(sim2Stats?.rxBytes ?: 0L)}  ↑ ${ByteFormatter.format(sim2Stats?.txBytes ?: 0L)}"
        binding.progressSim2.progress =
            if (trackedSimTotal > 0L) ((sim2Bytes * 100.0) / trackedSimTotal).toInt().coerceIn(0, 100) else 0
    }

    private fun todayRange(): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis to now
    }

    private fun monthlyRange(): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis to now
    }

    private fun utcDayToLocalStart(utcMillis: Long): Long {
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = utcMillis
        }
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
            set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
            set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun utcDayToLocalEnd(utcMillis: Long): Long {
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = utcMillis
        }
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
            set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
            set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis
    }
}
