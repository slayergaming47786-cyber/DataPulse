package com.datapulse.monitor

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.datapulse.monitor.databinding.ActivityMainBinding
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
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
    private enum class SimFilter { ALL, SIM_1, SIM_2 }
    private enum class PendingVpnAction { ARM_SCHEDULE, CUTOFF_NOW }

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: DataUsageRepository
    private lateinit var cutoffPrefs: CutoffPreferences

    private var currentMode: RangeMode = RangeMode.TODAY
    private var currentSimFilter: SimFilter = SimFilter.ALL
    private var customStartMs: Long = 0L
    private var customEndMs: Long = 0L
    private var lastSnapshot: DataUsageSnapshot? = null
    private var pendingVpnAction: PendingVpnAction? = null
    private var isUpdatingCutoffUi = false
    private var isRestoringToggle = false

    private val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

    private val cutoffStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == DataCutoffVpnService.ACTION_CUTOFF_STATE_CHANGED) {
                renderCutoffState()
            }
        }
    }

    private val phonePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updatePermissionBanners()
        refreshStats()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val action = pendingVpnAction
        pendingVpnAction = null
        if (result.resultCode == RESULT_OK) {
            when (action) {
                PendingVpnAction.ARM_SCHEDULE -> armCutoffSchedule()
                PendingVpnAction.CUTOFF_NOW -> activateCutoffNow()
                null -> Unit
            }
        } else {
            Toast.makeText(this, R.string.cutoff_vpn_required, Toast.LENGTH_LONG).show()
        }
        renderCutoffState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = DataUsageRepository(this)
        cutoffPrefs = CutoffPreferences(this)
        SimUsageWorker.schedule(this)

        val (startToday, endNow) = todayRange()
        customStartMs = startToday
        customEndMs = endNow

        if (savedInstanceState != null) {
            currentMode = runCatching {
                RangeMode.valueOf(savedInstanceState.getString(STATE_RANGE_MODE) ?: "")
            }.getOrDefault(RangeMode.TODAY)
            currentSimFilter = runCatching {
                SimFilter.valueOf(savedInstanceState.getString(STATE_SIM_FILTER) ?: "")
            }.getOrDefault(SimFilter.ALL)
            customStartMs = savedInstanceState.getLong(STATE_CUSTOM_START, startToday)
            customEndMs = savedInstanceState.getLong(STATE_CUSTOM_END, endNow)
        }

        setupListeners()
        syncFilterTogglesFromState()
        updatePermissionBanners()
        renderCutoffState()
        refreshStats()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_RANGE_MODE, currentMode.name)
        outState.putString(STATE_SIM_FILTER, currentSimFilter.name)
        outState.putLong(STATE_CUSTOM_START, customStartMs)
        outState.putLong(STATE_CUSTOM_END, customEndMs)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            cutoffStateReceiver,
            IntentFilter(DataCutoffVpnService.ACTION_CUTOFF_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        runCatching { unregisterReceiver(cutoffStateReceiver) }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (cutoffPrefs.load().cutoffActive && VpnService.prepare(this) != null) {
            cutoffPrefs.setCutoffActive(false)
        }
        updatePermissionBanners()
        renderCutoffState()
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
            if (!isChecked || isRestoringToggle) return@addOnButtonCheckedListener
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

        binding.toggleSimFilterGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || isRestoringToggle) return@addOnButtonCheckedListener
            currentSimFilter = when (checkedId) {
                R.id.btnSimFilter1 -> SimFilter.SIM_1
                R.id.btnSimFilter2 -> SimFilter.SIM_2
                else -> SimFilter.ALL
            }
            lastSnapshot?.let { renderSnapshot(it) }
        }

        binding.btnGrantExactAlarm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        }

        binding.btnPickCutoffTime.setOnClickListener {
            openCutoffTimePicker()
        }

        binding.toggleCutoffMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || isUpdatingCutoffUi) return@addOnButtonCheckedListener
            val selectedMode = if (checkedId == R.id.btnModeAllInternet) {
                CutoffBlockMode.ALL_INTERNET
            } else {
                CutoffBlockMode.MOBILE_ONLY
            }
            cutoffPrefs.setBlockMode(selectedMode)
            val config = cutoffPrefs.load()
            if (config.scheduleEnabled) {
                CutoffScheduler.scheduleAt(
                    this,
                    config.hour,
                    config.minute,
                    selectedMode,
                    config.repeatDaily
                )
            }
            if (config.cutoffActive && VpnService.prepare(this) == null) {
                DataCutoffVpnService.startCutoffNow(this)
            }
            renderCutoffState()
        }

        binding.switchRepeatDaily.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingCutoffUi) return@setOnCheckedChangeListener
            cutoffPrefs.setRepeatDaily(isChecked)
            val config = cutoffPrefs.load()
            if (config.scheduleEnabled) {
                CutoffScheduler.scheduleAt(
                    this,
                    config.hour,
                    config.minute,
                    config.blockMode,
                    isChecked
                )
            }
            renderCutoffState()
        }

        binding.btnScheduleCutoff.setOnClickListener {
            val config = cutoffPrefs.load()
            if (config.scheduleEnabled) {
                CutoffScheduler.cancelSchedule(this)
                renderCutoffState()
            } else {
                requestNotificationsIfNeeded()
                val prepareIntent = VpnService.prepare(this)
                if (prepareIntent != null) {
                    pendingVpnAction = PendingVpnAction.ARM_SCHEDULE
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    armCutoffSchedule()
                }
            }
        }

        binding.btnCutoffNowOrResume.setOnClickListener {
            val config = cutoffPrefs.load()
            if (config.cutoffActive) {
                DataCutoffVpnService.resumeDataNow(this)
                renderCutoffState()
            } else {
                requestNotificationsIfNeeded()
                val prepareIntent = VpnService.prepare(this)
                if (prepareIntent != null) {
                    pendingVpnAction = PendingVpnAction.CUTOFF_NOW
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    activateCutoffNow()
                }
            }
        }
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun armCutoffSchedule() {
        val config = cutoffPrefs.load()
        CutoffScheduler.scheduleAt(
            this,
            config.hour,
            config.minute,
            config.blockMode,
            config.repeatDaily
        )
        renderCutoffState()
    }

    private fun activateCutoffNow() {
        DataCutoffVpnService.startCutoffNow(this)
        renderCutoffState()
    }

    private fun openCutoffTimePicker() {
        if (supportFragmentManager.findFragmentByTag("cutoff_time_picker") != null) return
        val config = cutoffPrefs.load()
        val timeFormat = if (DateFormat.is24HourFormat(this)) {
            TimeFormat.CLOCK_24H
        } else {
            TimeFormat.CLOCK_12H
        }
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(timeFormat)
            .setHour(config.hour)
            .setMinute(config.minute)
            .setTitleText(getString(R.string.cutoff_time_label))
            .build()

        picker.addOnPositiveButtonClickListener {
            cutoffPrefs.setTime(picker.hour, picker.minute)
            val updated = cutoffPrefs.load()
            if (updated.scheduleEnabled) {
                CutoffScheduler.scheduleAt(
                    this,
                    picker.hour,
                    picker.minute,
                    updated.blockMode,
                    updated.repeatDaily
                )
            }
            renderCutoffState()
        }

        picker.show(supportFragmentManager, "cutoff_time_picker")
    }

    private fun renderCutoffState() {
        val config = cutoffPrefs.load()
        isUpdatingCutoffUi = true
        try {
            binding.layoutExactAlarmWarning.visibility =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    !CutoffScheduler.canScheduleExact(this)
                ) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, config.hour)
                set(Calendar.MINUTE, config.minute)
                set(Calendar.SECOND, 0)
            }
            binding.tvCutoffTime.text = DateFormat.getTimeFormat(this).format(cal.time)

            val modeButtonId = if (config.blockMode == CutoffBlockMode.ALL_INTERNET) {
                R.id.btnModeAllInternet
            } else {
                R.id.btnModeMobileOnly
            }
            if (binding.toggleCutoffMode.checkedButtonId != modeButtonId) {
                binding.toggleCutoffMode.check(modeButtonId)
            }
            if (binding.switchRepeatDaily.isChecked != config.repeatDaily) {
                binding.switchRepeatDaily.isChecked = config.repeatDaily
            }

            when {
                config.cutoffActive -> {
                    binding.tvCutoffStatusBadge.text = getString(R.string.cutoff_status_blocked)
                    binding.tvCutoffStatusBadge.setBackgroundColor(
                        ContextCompat.getColor(this, R.color.danger_bg)
                    )
                    binding.tvCutoffStatusBadge.setTextColor(
                        ContextCompat.getColor(this, R.color.danger_text)
                    )
                    val modeLabel = if (config.blockMode == CutoffBlockMode.ALL_INTERNET) {
                        "All internet"
                    } else {
                        "Mobile data"
                    }
                    binding.tvCutoffNextRun.text =
                        "$modeLabel blocked until you tap Resume Data"
                    binding.btnCutoffNowOrResume.text = getString(R.string.cutoff_resume_btn)
                    binding.btnCutoffNowOrResume.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(this, R.color.danger_accent))
                    binding.btnCutoffNowOrResume.setTextColor(
                        ContextCompat.getColor(this, android.R.color.white)
                    )
                }
                config.scheduleEnabled -> {
                    binding.tvCutoffStatusBadge.text = getString(R.string.cutoff_status_scheduled)
                    binding.tvCutoffStatusBadge.setBackgroundColor(
                        ContextCompat.getColor(this, R.color.success_bg)
                    )
                    binding.tvCutoffStatusBadge.setTextColor(
                        ContextCompat.getColor(this, R.color.success_text)
                    )
                    val nextStr = if (config.nextTriggerMs > 0L) {
                        val dayFmt = SimpleDateFormat("dd MMM", Locale.getDefault())
                        val timeStr = DateFormat.getTimeFormat(this).format(Date(config.nextTriggerMs))
                        val repeatTag = if (config.repeatDaily) " (Daily)" else ""
                        "Armed for ${dayFmt.format(Date(config.nextTriggerMs))}, $timeStr$repeatTag"
                    } else {
                        "Armed"
                    }
                    binding.tvCutoffNextRun.text = nextStr
                    binding.btnCutoffNowOrResume.text = getString(R.string.cutoff_now_btn)
                    binding.btnCutoffNowOrResume.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(this, R.color.bg_card_subtle))
                    binding.btnCutoffNowOrResume.setTextColor(
                        ContextCompat.getColor(this, R.color.text_primary)
                    )
                }
                else -> {
                    binding.tvCutoffStatusBadge.text = getString(R.string.cutoff_status_off)
                    binding.tvCutoffStatusBadge.setBackgroundColor(
                        ContextCompat.getColor(this, R.color.bg_card_subtle)
                    )
                    binding.tvCutoffStatusBadge.setTextColor(
                        ContextCompat.getColor(this, R.color.text_secondary)
                    )
                    binding.tvCutoffNextRun.text = "Not scheduled"
                    binding.btnCutoffNowOrResume.text = getString(R.string.cutoff_now_btn)
                    binding.btnCutoffNowOrResume.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(this, R.color.bg_card_subtle))
                    binding.btnCutoffNowOrResume.setTextColor(
                        ContextCompat.getColor(this, R.color.text_primary)
                    )
                }
            }

            binding.btnScheduleCutoff.text = if (config.scheduleEnabled) {
                getString(R.string.cutoff_cancel_btn)
            } else {
                getString(R.string.cutoff_arm_btn)
            }
        } finally {
            isUpdatingCutoffUi = false
        }
    }

    private fun openCustomDatePicker() {
        if (supportFragmentManager.findFragmentByTag("custom_date_range_picker") != null) return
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

    private fun syncFilterTogglesFromState() {
        isRestoringToggle = true
        try {
            when (currentMode) {
                RangeMode.TODAY -> binding.toggleRangeGroup.check(R.id.btnTabToday)
                RangeMode.MONTHLY -> binding.toggleRangeGroup.check(R.id.btnTabMonthly)
                RangeMode.CUSTOM -> binding.toggleRangeGroup.check(R.id.btnTabCustom)
            }
            when (currentSimFilter) {
                SimFilter.ALL -> binding.toggleSimFilterGroup.check(R.id.btnSimFilterAll)
                SimFilter.SIM_1 -> binding.toggleSimFilterGroup.check(R.id.btnSimFilter1)
                SimFilter.SIM_2 -> binding.toggleSimFilterGroup.check(R.id.btnSimFilter2)
            }
        } finally {
            isRestoringToggle = false
        }
    }

    private fun restorePreviousToggle() {
        isRestoringToggle = true
        try {
            when (currentMode) {
                RangeMode.TODAY -> binding.toggleRangeGroup.check(R.id.btnTabToday)
                RangeMode.MONTHLY -> binding.toggleRangeGroup.check(R.id.btnTabMonthly)
                RangeMode.CUSTOM -> binding.toggleRangeGroup.check(R.id.btnTabCustom)
            }
        } finally {
            isRestoringToggle = false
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
            lastSnapshot = snapshot
            renderSnapshot(snapshot)
        }
    }

    private fun renderSnapshot(snapshot: DataUsageSnapshot) {
        val mobile = snapshot.mobile.totalBytes
        val wifi = snapshot.wifi.totalBytes

        val slot0Info = snapshot.simSlots.firstOrNull { it.slotIndex == 0 }
        val slot1Info = snapshot.simSlots.firstOrNull { it.slotIndex == 1 }
        val sim1Stats = snapshot.simUsageBySlot[0]
        val sim2Stats = snapshot.simUsageBySlot[1]

        val sim1Bytes = sim1Stats?.totalBytes ?: 0L
        val sim2Bytes = sim2Stats?.totalBytes ?: 0L
        val trackedSimTotal = sim1Bytes + sim2Bytes

        val sim1Carrier = slot0Info?.carrierName ?: sim1Stats?.carrierName
        val sim2Carrier = slot1Info?.carrierName ?: sim2Stats?.carrierName

        binding.btnSimFilter1.text = if (sim1Carrier != null) "SIM 1 • $sim1Carrier" else "SIM 1"
        binding.btnSimFilter2.text = if (sim2Carrier != null) "SIM 2 • $sim2Carrier" else "SIM 2"

        when (currentSimFilter) {
            SimFilter.ALL -> {
                val total = snapshot.totalBytes
                binding.tvTotalCardTitle.text = getString(R.string.total_data_label)
                binding.tvTotalUsage.text = ByteFormatter.format(total)
                binding.tvTotalRxTx.text =
                    "Download: ${ByteFormatter.format(snapshot.totalRxBytes)}  •  Upload: ${ByteFormatter.format(snapshot.totalTxBytes)}"

                val mobilePct =
                    if (total > 0L) ((mobile * 100.0) / total).toInt().coerceIn(0, 100) else 0
                val wifiPct = if (total > 0L) (100 - mobilePct) else 0
                binding.progressMobileVsWifi.setIndicatorColor(
                    ContextCompat.getColor(this, R.color.accent_mobile)
                )
                binding.progressMobileVsWifi.trackColor =
                    ContextCompat.getColor(this, R.color.accent_wifi)
                binding.progressMobileVsWifi.progress = if (total > 0L) mobilePct else 0
                binding.tvMobileShareLabel.text = "Mobile $mobilePct%"
                binding.tvMobileShareLabel.setTextColor(
                    ContextCompat.getColor(this, R.color.accent_mobile)
                )
                binding.tvWifiShareLabel.text = "Wi-Fi $wifiPct%"
                binding.tvWifiShareLabel.setTextColor(
                    ContextCompat.getColor(this, R.color.accent_wifi)
                )
            }
            SimFilter.SIM_1, SimFilter.SIM_2 -> {
                val isSim1 = currentSimFilter == SimFilter.SIM_1
                val slotNum = if (isSim1) 1 else 2
                val carrier = if (isSim1) sim1Carrier else sim2Carrier
                val stats = if (isSim1) sim1Stats else sim2Stats
                val simBytes = stats?.totalBytes ?: 0L
                val simRx = stats?.rxBytes ?: 0L
                val simTx = stats?.txBytes ?: 0L
                val simColor = ContextCompat.getColor(
                    this,
                    if (isSim1) R.color.accent_sim1 else R.color.accent_sim2
                )
                val label = if (carrier != null) "SIM $slotNum ($carrier)" else "SIM $slotNum"

                binding.tvTotalCardTitle.text = "Total Data • $label"
                binding.tvTotalUsage.text = ByteFormatter.format(simBytes)
                binding.tvTotalRxTx.text =
                    "Download: ${ByteFormatter.format(simRx)}  •  Upload: ${ByteFormatter.format(simTx)}"

                val simPct = if (trackedSimTotal > 0L) {
                    ((simBytes * 100.0) / trackedSimTotal).toInt().coerceIn(0, 100)
                } else {
                    0
                }
                val otherPct = if (trackedSimTotal > 0L) (100 - simPct) else 0

                binding.progressMobileVsWifi.setIndicatorColor(simColor)
                binding.progressMobileVsWifi.trackColor =
                    ContextCompat.getColor(this, R.color.bg_card_subtle)
                binding.progressMobileVsWifi.progress = simPct
                binding.tvMobileShareLabel.text = "SIM $slotNum: $simPct% of tracked mobile"
                binding.tvMobileShareLabel.setTextColor(simColor)
                binding.tvWifiShareLabel.text = "Other SIM: $otherPct%"
                binding.tvWifiShareLabel.setTextColor(
                    ContextCompat.getColor(this, R.color.text_secondary)
                )
            }
        }

        binding.tvMobileUsage.text = ByteFormatter.format(mobile)
        binding.tvMobileRxTx.text =
            "↓ ${ByteFormatter.format(snapshot.mobile.rxBytes)}  ↑ ${ByteFormatter.format(snapshot.mobile.txBytes)}"

        binding.tvWifiUsage.text = ByteFormatter.format(wifi)
        binding.tvWifiRxTx.text =
            "↓ ${ByteFormatter.format(snapshot.wifi.rxBytes)}  ↑ ${ByteFormatter.format(snapshot.wifi.txBytes)}"

        binding.tvActiveSimBadge.text = "Active: ${snapshot.activeDataSimLabel}"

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

    companion object {
        private const val STATE_RANGE_MODE = "state_range_mode"
        private const val STATE_SIM_FILTER = "state_sim_filter"
        private const val STATE_CUSTOM_START = "state_custom_start"
        private const val STATE_CUSTOM_END = "state_custom_end"
    }
}
