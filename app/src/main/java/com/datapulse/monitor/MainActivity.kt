package com.datapulse.monitor

import android.Manifest
import android.annotation.SuppressLint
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
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.datapulse.monitor.databinding.ActivityMainBinding
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    private lateinit var screenOnPrefs: ScreenOnPreferences

    private var currentMode: RangeMode = RangeMode.TODAY
    private var currentSimFilter: SimFilter = SimFilter.ALL
    private var customStartMs: Long = 0L
    private var customEndMs: Long = 0L
    private var lastSnapshot: DataUsageSnapshot? = null
    private var pendingVpnAction: PendingVpnAction? = null
    private var isUpdatingCutoffUi = false
    private var isRestoringToggle = false

    private val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
    private val amPmTimeFormat = SimpleDateFormat("hh:mm a", Locale.US)

    private val stateAndSimReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                DataCutoffVpnService.ACTION_CUTOFF_STATE_CHANGED -> renderCutoffState()
                KeepScreenOnService.ACTION_SCREEN_ON_STATE_CHANGED -> renderScreenOnState()
            }
        }
    }

    private val simSwitchReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_DEFAULT_DATA_SUB_CHANGED) {
                refreshStats()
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
        screenOnPrefs = ScreenOnPreferences(this)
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
        renderScreenOnState()
        startLiveForegroundRefreshLoop()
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
        val appFilter = IntentFilter().apply {
            addAction(DataCutoffVpnService.ACTION_CUTOFF_STATE_CHANGED)
            addAction(KeepScreenOnService.ACTION_SCREEN_ON_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            stateAndSimReceiver,
            appFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            simSwitchReceiver,
            IntentFilter(ACTION_DEFAULT_DATA_SUB_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onStop() {
        runCatching { unregisterReceiver(stateAndSimReceiver) }
        runCatching { unregisterReceiver(simSwitchReceiver) }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (cutoffPrefs.load().cutoffActive && VpnService.prepare(this) != null) {
            cutoffPrefs.setCutoffActive(false)
        }
        updatePermissionBanners()
        renderCutoffState()
        renderScreenOnState()
        refreshStats()
    }

    private fun startLiveForegroundRefreshLoop() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(5_000L)
                    refreshStats()
                    renderCutoffState()
                    renderScreenOnState()
                }
            }
        }
    }

    @SuppressLint("BatteryLife")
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

        binding.btnDisableBatteryOpt.setOnClickListener {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            runCatching { startActivity(intent) }.onFailure {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        binding.btnPickCutoffDate.setOnClickListener {
            val config = cutoffPrefs.load()
            openSingleDatePicker(
                tag = "cutoff_date_picker",
                title = getString(R.string.cutoff_pick_date),
                initialYear = config.year,
                initialMonth = config.month,
                initialDay = config.dayOfMonth
            ) { y, m, d ->
                cutoffPrefs.setDate(y, m, d)
                val updated = cutoffPrefs.load()
                if (updated.scheduleEnabled) {
                    val triggerMs = CutoffScheduler.computeTriggerMs(
                        y, m, d, updated.hour, updated.minute
                    )
                    if (triggerMs > System.currentTimeMillis()) {
                        CutoffScheduler.scheduleAtExactDateTime(
                            this, triggerMs, updated.blockMode, updated.repeatDaily
                        )
                    } else {
                        CutoffScheduler.cancelSchedule(this)
                        Toast.makeText(this, R.string.cutoff_past_time_error, Toast.LENGTH_LONG).show()
                    }
                }
                renderCutoffState()
            }
        }

        binding.btnPickCutoffTime.setOnClickListener {
            val config = cutoffPrefs.load()
            openAmPmTimePicker(
                tag = "cutoff_time_picker",
                title = getString(R.string.cutoff_pick_time),
                initialHour = config.hour,
                initialMinute = config.minute
            ) { hour, minute ->
                cutoffPrefs.setTime(hour, minute)
                val updated = cutoffPrefs.load()
                if (updated.scheduleEnabled) {
                    val triggerMs = CutoffScheduler.computeTriggerMs(
                        updated.year, updated.month, updated.dayOfMonth, hour, minute
                    )
                    if (triggerMs > System.currentTimeMillis()) {
                        CutoffScheduler.scheduleAtExactDateTime(
                            this, triggerMs, updated.blockMode, updated.repeatDaily
                        )
                    } else {
                        CutoffScheduler.cancelSchedule(this)
                        Toast.makeText(this, R.string.cutoff_past_time_error, Toast.LENGTH_LONG).show()
                    }
                }
                renderCutoffState()
            }
        }

        binding.toggleCutoffMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || isUpdatingCutoffUi) return@addOnButtonCheckedListener
            val selectedMode = if (checkedId == R.id.btnModeMobileOnly) {
                CutoffBlockMode.MOBILE_ONLY
            } else {
                CutoffBlockMode.ALL_INTERNET
            }
            cutoffPrefs.setBlockMode(selectedMode)
            val config = cutoffPrefs.load()
            if (config.scheduleEnabled && config.nextTriggerMs > System.currentTimeMillis()) {
                CutoffScheduler.scheduleAtExactDateTime(
                    this,
                    config.nextTriggerMs,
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
            if (config.scheduleEnabled && config.nextTriggerMs > System.currentTimeMillis()) {
                CutoffScheduler.scheduleAtExactDateTime(
                    this,
                    config.nextTriggerMs,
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
                val triggerMs = CutoffScheduler.computeTriggerMs(
                    config.year, config.month, config.dayOfMonth, config.hour, config.minute
                )
                if (triggerMs <= System.currentTimeMillis()) {
                    Toast.makeText(this, R.string.cutoff_past_time_error, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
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

        // Schedule Screen On listeners
        binding.btnPickScreenOnDate.setOnClickListener {
            val config = screenOnPrefs.load()
            openSingleDatePicker(
                tag = "screen_on_date_picker",
                title = getString(R.string.cutoff_pick_date),
                initialYear = config.year,
                initialMonth = config.month,
                initialDay = config.dayOfMonth
            ) { y, m, d ->
                screenOnPrefs.setDate(y, m, d)
                val updated = screenOnPrefs.load()
                if (updated.active) {
                    val untilMs = CutoffScheduler.computeTriggerMs(
                        y, m, d, updated.hour, updated.minute
                    )
                    if (untilMs > System.currentTimeMillis()) {
                        KeepScreenOnService.startUntil(this, untilMs)
                    } else {
                        KeepScreenOnService.stopNow(this)
                        Toast.makeText(this, R.string.cutoff_past_time_error, Toast.LENGTH_LONG).show()
                    }
                }
                renderScreenOnState()
            }
        }

        binding.btnPickScreenOnTime.setOnClickListener {
            val config = screenOnPrefs.load()
            openAmPmTimePicker(
                tag = "screen_on_time_picker",
                title = getString(R.string.cutoff_pick_time),
                initialHour = config.hour,
                initialMinute = config.minute
            ) { hour, minute ->
                screenOnPrefs.setTime(hour, minute)
                val updated = screenOnPrefs.load()
                if (updated.active) {
                    val untilMs = CutoffScheduler.computeTriggerMs(
                        updated.year, updated.month, updated.dayOfMonth, hour, minute
                    )
                    if (untilMs > System.currentTimeMillis()) {
                        KeepScreenOnService.startUntil(this, untilMs)
                    } else {
                        KeepScreenOnService.stopNow(this)
                        Toast.makeText(this, R.string.cutoff_past_time_error, Toast.LENGTH_LONG).show()
                    }
                }
                renderScreenOnState()
            }
        }

        binding.btnToggleScreenOn.setOnClickListener {
            val config = screenOnPrefs.load()
            if (config.active) {
                KeepScreenOnService.stopNow(this)
                renderScreenOnState()
            } else {
                val untilMs = CutoffScheduler.computeTriggerMs(
                    config.year, config.month, config.dayOfMonth, config.hour, config.minute
                )
                if (untilMs <= System.currentTimeMillis()) {
                    Toast.makeText(this, R.string.cutoff_past_time_error, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                requestNotificationsIfNeeded()
                KeepScreenOnService.startUntil(this, untilMs)
                renderScreenOnState()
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
        val triggerMs = CutoffScheduler.computeTriggerMs(
            config.year, config.month, config.dayOfMonth, config.hour, config.minute
        )
        if (triggerMs <= System.currentTimeMillis()) {
            Toast.makeText(this, R.string.cutoff_past_time_error, Toast.LENGTH_LONG).show()
            return
        }
        CutoffScheduler.scheduleAtExactDateTime(
            this,
            triggerMs,
            config.blockMode,
            config.repeatDaily
        )
        renderCutoffState()
    }

    private fun activateCutoffNow() {
        DataCutoffVpnService.startCutoffNow(this)
        renderCutoffState()
    }

    private fun openSingleDatePicker(
        tag: String,
        title: String,
        initialYear: Int,
        initialMonth: Int,
        initialDay: Int,
        onPicked: (year: Int, month: Int, dayOfMonth: Int) -> Unit
    ) {
        if (supportFragmentManager.findFragmentByTag(tag) != null) return
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(initialYear, initialMonth, initialDay, 0, 0, 0)
        }
        val constraints = CalendarConstraints.Builder()
            .setValidator(DateValidatorPointForward.now())
            .build()
        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(title)
            .setSelection(utcCal.timeInMillis)
            .setCalendarConstraints(constraints)
            .build()

        picker.addOnPositiveButtonClickListener { utcMs ->
            val pickedUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = utcMs
            }
            onPicked(
                pickedUtc.get(Calendar.YEAR),
                pickedUtc.get(Calendar.MONTH),
                pickedUtc.get(Calendar.DAY_OF_MONTH)
            )
        }
        picker.show(supportFragmentManager, tag)
    }

    private fun openAmPmTimePicker(
        tag: String,
        title: String,
        initialHour: Int,
        initialMinute: Int,
        onPicked: (hour: Int, minute: Int) -> Unit
    ) {
        if (supportFragmentManager.findFragmentByTag(tag) != null) return
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_12H)
            .setHour(initialHour)
            .setMinute(initialMinute)
            .setTitleText(title)
            .build()

        picker.addOnPositiveButtonClickListener {
            onPicked(picker.hour, picker.minute)
        }
        picker.show(supportFragmentManager, tag)
    }

    private fun formatDateAndTime(
        year: Int,
        month: Int,
        dayOfMonth: Int,
        hour: Int,
        minute: Int
    ): Pair<String, String> {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, dayOfMonth)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
        }
        return dateFormat.format(cal.time) to amPmTimeFormat.format(cal.time)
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

            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            binding.layoutBatteryWarning.visibility =
                if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

            val (dateText, timeText) = formatDateAndTime(
                config.year, config.month, config.dayOfMonth, config.hour, config.minute
            )
            binding.tvCutoffDate.text = dateText
            binding.tvCutoffTime.text = timeText

            val modeButtonId = if (config.blockMode == CutoffBlockMode.MOBILE_ONLY) {
                R.id.btnModeMobileOnly
            } else {
                R.id.btnModeAllInternet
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
                        "Total 0 KB shutdown"
                    } else {
                        "Mobile data cut-off"
                    }
                    binding.tvCutoffNextRun.text =
                        "$modeLabel active until you tap Resume Data"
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
                        val dt = Date(config.nextTriggerMs)
                        val repeatTag = if (config.repeatDaily) " (Repeats daily)" else ""
                        "Armed for ${dateFormat.format(dt)}, ${amPmTimeFormat.format(dt)}$repeatTag"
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

    private fun renderScreenOnState() {
        val config = screenOnPrefs.load()
        val now = System.currentTimeMillis()
        val isActive = config.active && config.untilMs > now

        if (config.active && config.untilMs <= now) {
            KeepScreenOnService.stopNow(this)
        }

        if (isActive) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        val (dateText, timeText) = formatDateAndTime(
            config.year, config.month, config.dayOfMonth, config.hour, config.minute
        )
        binding.tvScreenOnDate.text = dateText
        binding.tvScreenOnTime.text = timeText

        if (isActive) {
            binding.tvScreenOnStatusBadge.text = getString(R.string.screen_status_on)
            binding.tvScreenOnStatusBadge.setBackgroundColor(
                ContextCompat.getColor(this, R.color.success_bg)
            )
            binding.tvScreenOnStatusBadge.setTextColor(
                ContextCompat.getColor(this, R.color.success_text)
            )
            val untilDate = Date(config.untilMs)
            binding.tvScreenOnStatusDetail.text =
                "Screen kept awake until ${dateFormat.format(untilDate)}, ${amPmTimeFormat.format(untilDate)}"
            binding.btnToggleScreenOn.text = getString(R.string.screen_stop_btn)
            binding.btnToggleScreenOn.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.danger_accent))
            binding.btnToggleScreenOn.setTextColor(
                ContextCompat.getColor(this, android.R.color.white)
            )
        } else {
            binding.tvScreenOnStatusBadge.text = getString(R.string.screen_status_off)
            binding.tvScreenOnStatusBadge.setBackgroundColor(
                ContextCompat.getColor(this, R.color.bg_card_subtle)
            )
            binding.tvScreenOnStatusBadge.setTextColor(
                ContextCompat.getColor(this, R.color.text_secondary)
            )
            binding.tvScreenOnStatusDetail.text = "Not active"
            binding.btnToggleScreenOn.text = getString(R.string.screen_start_btn)
            binding.btnToggleScreenOn.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_primary))
            binding.btnToggleScreenOn.setTextColor(
                ContextCompat.getColor(this, android.R.color.white)
            )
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
                binding.tvTotalRxTx.text = if (snapshot.isOsPerSimAvailable) {
                    "Download: ${ByteFormatter.format(simRx)}  •  Upload: ${ByteFormatter.format(simTx)}"
                } else {
                    "↓ ${ByteFormatter.format(simRx)}  ↑ ${ByteFormatter.format(simTx)}  •  All Mobile (range): ${ByteFormatter.format(mobile)}"
                }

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
                binding.tvMobileShareLabel.text = "SIM $slotNum: $simPct% of mobile"
                binding.tvMobileShareLabel.setTextColor(simColor)
                binding.tvWifiShareLabel.text = if (snapshot.isOsPerSimAvailable) {
                    "Other SIM: $otherPct%"
                } else {
                    "Live tracked since install"
                }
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
        private const val ACTION_DEFAULT_DATA_SUB_CHANGED =
            "android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED"
    }
}
