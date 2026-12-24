package com.alan.carrybox

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.alan.carrybox.monitor.MonitorConfig
import com.alan.carrybox.monitor.MonitorConfigStore
import com.alan.carrybox.monitor.PushConfig
import com.alan.carrybox.monitor.PushPolicy
import com.alan.carrybox.monitor.TaskerAuthManager
import com.alan.carrybox.monitor.TimeFormatters
import com.alan.carrybox.monitor.UsageDatabaseHelper
import com.alan.carrybox.monitor.UsagePushManager
import com.alan.carrybox.monitor.UsageRepository
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.concurrent.Executors

/**
 * Native Android settings & diagnostics screen for:
 * 1. Foreground monitoring authorization, start/stop toggle, throttling/retention settings
 * 2. Tasker authenticated query enablement, local key generation/rotation, and cursor management
 * 3. Active server push configuration (off by default), manual push trigger, and retry status
 */
class UsageMonitorSettingsActivity : AppCompatActivity() {

    private val bgExecutor = Executors.newSingleThreadExecutor()

    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var btnOpenAccessibilitySettings: Button
    private lateinit var switchMonitoringEnabled: SwitchMaterial
    private lateinit var tvStorageStatus: TextView
    private lateinit var etThrottleMs: EditText
    private lateinit var etDedupeMs: EditText
    private lateinit var etMaxRecords: EditText
    private lateinit var etRetentionDays: EditText
    private lateinit var cbFilterEmptyTitle: CheckBox
    private lateinit var btnSaveMonitorConfig: Button
    private lateinit var btnRefreshStatus: Button
    private lateinit var btnClearLocalRecords: Button

    private lateinit var switchTaskerEnabled: SwitchMaterial
    private lateinit var tvTaskerKeyStatus: TextView
    private lateinit var btnGenerateTaskerKey: Button
    private lateinit var btnCopyTaskerKey: Button
    private lateinit var btnResetTaskerCursor: Button

    private lateinit var switchPushEnabled: SwitchMaterial
    private lateinit var etPushUrl: EditText
    private lateinit var cbAllowInsecureHttp: CheckBox
    private lateinit var etPushHeaderName: EditText
    private lateinit var etPushHeaderPrefix: EditText
    private lateinit var etPushToken: EditText
    private lateinit var tvPushTokenStatus: TextView
    private lateinit var etPushIntervalSec: EditText
    private lateinit var etPushBatchSize: EditText
    private lateinit var tvPushStatus: TextView
    private lateinit var btnSavePushConfig: Button
    private lateinit var btnPushNow: Button
    private lateinit var btnClearPushToken: Button
    private lateinit var btnResetPushCursor: Button

    private var bindingUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_usage_monitor_settings)

        val root: View = findViewById(R.id.monitor_settings_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        bindViews()
        loadSavedConfigIntoFields()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        refreshLiveStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        bgExecutor.shutdown()
    }

    private fun bindViews() {
        tvAccessibilityStatus = findViewById(R.id.tv_accessibility_status)
        btnOpenAccessibilitySettings = findViewById(R.id.btn_open_accessibility_settings)
        switchMonitoringEnabled = findViewById(R.id.switch_monitoring_enabled)
        tvStorageStatus = findViewById(R.id.tv_storage_status)
        etThrottleMs = findViewById(R.id.et_throttle_ms)
        etDedupeMs = findViewById(R.id.et_dedupe_ms)
        etMaxRecords = findViewById(R.id.et_max_records)
        etRetentionDays = findViewById(R.id.et_retention_days)
        cbFilterEmptyTitle = findViewById(R.id.cb_filter_empty_title)
        btnSaveMonitorConfig = findViewById(R.id.btn_save_monitor_config)
        btnRefreshStatus = findViewById(R.id.btn_refresh_status)
        btnClearLocalRecords = findViewById(R.id.btn_clear_local_records)

        switchTaskerEnabled = findViewById(R.id.switch_tasker_enabled)
        tvTaskerKeyStatus = findViewById(R.id.tv_tasker_key_status)
        btnGenerateTaskerKey = findViewById(R.id.btn_generate_tasker_key)
        btnCopyTaskerKey = findViewById(R.id.btn_copy_tasker_key)
        btnResetTaskerCursor = findViewById(R.id.btn_reset_tasker_cursor)

        switchPushEnabled = findViewById(R.id.switch_push_enabled)
        etPushUrl = findViewById(R.id.et_push_url)
        cbAllowInsecureHttp = findViewById(R.id.cb_allow_insecure_http)
        etPushHeaderName = findViewById(R.id.et_push_header_name)
        etPushHeaderPrefix = findViewById(R.id.et_push_header_prefix)
        etPushToken = findViewById(R.id.et_push_token)
        tvPushTokenStatus = findViewById(R.id.tv_push_token_status)
        etPushIntervalSec = findViewById(R.id.et_push_interval_sec)
        etPushBatchSize = findViewById(R.id.et_push_batch_size)
        tvPushStatus = findViewById(R.id.tv_push_status)
        btnSavePushConfig = findViewById(R.id.btn_save_push_config)
        btnPushNow = findViewById(R.id.btn_push_now)
        btnClearPushToken = findViewById(R.id.btn_clear_push_token)
        btnResetPushCursor = findViewById(R.id.btn_reset_push_cursor)
    }

    private fun loadSavedConfigIntoFields() {
        bindingUi = true
        try {
            val monitorConfig = MonitorConfigStore.getMonitorConfig(this)
            switchMonitoringEnabled.isChecked = monitorConfig.monitoringEnabled
            etThrottleMs.setText(monitorConfig.throttleMs.toString())
            etDedupeMs.setText(monitorConfig.dedupeWindowMs.toString())
            etMaxRecords.setText(monitorConfig.maxRecords.toString())
            etRetentionDays.setText(monitorConfig.retentionDays.toString())
            cbFilterEmptyTitle.isChecked = monitorConfig.filterEmptyTitle

            switchTaskerEnabled.isChecked = TaskerAuthManager.isTaskerQueryEnabled(this)

            val pushConfig = MonitorConfigStore.getPushConfig(this)
            switchPushEnabled.isChecked = pushConfig.enabled
            etPushUrl.setText(pushConfig.endpointUrl)
            cbAllowInsecureHttp.isChecked = pushConfig.allowInsecureHttp
            etPushHeaderName.setText(pushConfig.authHeaderName)
            etPushHeaderPrefix.setText(pushConfig.authHeaderPrefix)
            etPushToken.setText("")
            etPushIntervalSec.setText(pushConfig.intervalSeconds.toString())
            etPushBatchSize.setText(pushConfig.batchSize.toString())
        } finally {
            bindingUi = false
        }
    }

    private fun setupListeners() {
        btnOpenAccessibilitySettings.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                showToast("无法打开系统无障碍设置")
            }
        }

        switchMonitoringEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUi) return@setOnCheckedChangeListener
            MonitorConfigStore.setMonitoringEnabled(this, isChecked)
            if (isChecked && !isUsageAccessibilityEnabled()) {
                showToast("已开启记录开关，请同时在系统无障碍设置中启用 CarryBox 服务")
            } else {
                showToast(if (isChecked) "已开启本地前台记录" else "已停止本地前台记录")
            }
            refreshLiveStatus()
        }

        btnSaveMonitorConfig.setOnClickListener {
            val config = MonitorConfig(
                monitoringEnabled = switchMonitoringEnabled.isChecked,
                throttleMs = etThrottleMs.text.toString().trim().toLongOrNull()
                    ?: MonitorConfig.DEFAULT_THROTTLE_MS,
                dedupeWindowMs = etDedupeMs.text.toString().trim().toLongOrNull()
                    ?: MonitorConfig.DEFAULT_DEDUPE_WINDOW_MS,
                maxRecords = etMaxRecords.text.toString().trim().toIntOrNull()
                    ?: MonitorConfig.DEFAULT_MAX_RECORDS,
                retentionDays = etRetentionDays.text.toString().trim().toIntOrNull()
                    ?: MonitorConfig.DEFAULT_RETENTION_DAYS,
                filterEmptyTitle = cbFilterEmptyTitle.isChecked
            ).sanitized()

            MonitorConfigStore.saveMonitorConfig(this, config)
            etThrottleMs.setText(config.throttleMs.toString())
            etDedupeMs.setText(config.dedupeWindowMs.toString())
            etMaxRecords.setText(config.maxRecords.toString())
            etRetentionDays.setText(config.retentionDays.toString())

            runInBackground {
                UsageRepository.getInstance(applicationContext).pruneOldRecords(config)
                runOnUiIfAlive {
                    showToast("监控参数已保存并应用清理上限")
                    refreshLiveStatus()
                }
            }
        }

        btnRefreshStatus.setOnClickListener {
            refreshLiveStatus()
            showToast("已刷新状态")
        }

        btnClearLocalRecords.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("清空本地历史队列")
                .setMessage("确定删除本地 SQLite 中全部前台记录并重置游标吗？此操作不可撤销。")
                .setPositiveButton("确定清空") { _, _ ->
                    runInBackground {
                        UsageRepository.getInstance(applicationContext).clearAllRecords()
                        runOnUiIfAlive {
                            showToast("已清空本地历史记录")
                            refreshLiveStatus()
                        }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        switchTaskerEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUi) return@setOnCheckedChangeListener
            if (isChecked && !TaskerAuthManager.hasAccessKey(this)) {
                TaskerAuthManager.generateAndSaveNewAccessKey(this)
                showToast("已自动生成本地 Tasker 密钥并启用鉴权查询")
            } else {
                showToast(if (isChecked) "已启用 Tasker 鉴权查询" else "已关闭 Tasker 鉴权查询")
            }
            TaskerAuthManager.setTaskerQueryEnabled(this, isChecked)
            refreshLiveStatus()
        }

        btnGenerateTaskerKey.setOnClickListener {
            val newKey = TaskerAuthManager.generateAndSaveNewAccessKey(this)
            copyTextToClipboard("CarryBox Tasker Key", newKey)
            showToast("已生成新密钥并复制到剪贴板，请更新 Tasker 变量（切勿写入源码）")
            refreshLiveStatus()
        }

        btnCopyTaskerKey.setOnClickListener {
            val key = TaskerAuthManager.getAccessKey(this)
            if (key.isNullOrEmpty()) {
                showToast("尚未生成密钥，请先点击“生成/轮换密钥”")
            } else {
                copyTextToClipboard("CarryBox Tasker Key", key)
                showToast("已复制 Tasker 访问密钥到剪贴板")
            }
        }

        btnResetTaskerCursor.setOnClickListener {
            runInBackground {
                UsageRepository.getInstance(applicationContext)
                    .resetCursor(UsageDatabaseHelper.CURSOR_TASKER)
                runOnUiIfAlive {
                    showToast("Tasker 同步游标已重置为 0")
                    refreshLiveStatus()
                }
            }
        }

        btnSavePushConfig.setOnClickListener {
            savePushSettingsFromForm(validateWhenEnabled = true)
        }

        switchPushEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUi) return@setOnCheckedChangeListener
            if (!isChecked) {
                val current = MonitorConfigStore.getPushConfig(this).copy(enabled = false)
                MonitorConfigStore.savePushConfig(this, current)
                UsagePushManager.cancelAllSchedules(this)
                showToast("已关闭主动推送")
                refreshLiveStatus()
            } else {
                val savedOk = savePushSettingsFromForm(validateWhenEnabled = true)
                if (!savedOk) {
                    bindingUi = true
                    switchPushEnabled.isChecked = false
                    bindingUi = false
                }
            }
        }

        btnPushNow.setOnClickListener {
            val savedOk = savePushSettingsFromForm(validateWhenEnabled = false, validateUrlNow = true)
            if (!savedOk) return@setOnClickListener
            btnPushNow.isEnabled = false
            showToast("正在后台执行推送...")
            UsagePushManager.pushNowAsync(this, allowWhenDisabled = true) { result ->
                runOnUiIfAlive {
                    btnPushNow.isEnabled = true
                    showToast(result.message)
                    refreshLiveStatus()
                }
            }
        }

        btnClearPushToken.setOnClickListener {
            MonitorConfigStore.clearPushToken(this)
            etPushToken.setText("")
            showToast("已清除本地保存的推送 Token")
            refreshLiveStatus()
        }

        btnResetPushCursor.setOnClickListener {
            runInBackground {
                UsageRepository.getInstance(applicationContext)
                    .resetCursor(UsageDatabaseHelper.CURSOR_SERVER_PUSH)
                runOnUiIfAlive {
                    showToast("主动推送游标已重置为 0")
                    refreshLiveStatus()
                }
            }
        }
    }

    private fun savePushSettingsFromForm(
        validateWhenEnabled: Boolean,
        validateUrlNow: Boolean = false
    ): Boolean {
        val candidateConfig = PushConfig(
            enabled = switchPushEnabled.isChecked,
            endpointUrl = etPushUrl.text.toString().trim(),
            authHeaderName = etPushHeaderName.text.toString().trim()
                .ifEmpty { PushConfig.DEFAULT_AUTH_HEADER_NAME },
            authHeaderPrefix = etPushHeaderPrefix.text.toString(),
            intervalSeconds = etPushIntervalSec.text.toString().trim().toIntOrNull()
                ?: PushConfig.DEFAULT_INTERVAL_SECONDS,
            batchSize = etPushBatchSize.text.toString().trim().toIntOrNull()
                ?: PushConfig.DEFAULT_BATCH_SIZE,
            allowInsecureHttp = cbAllowInsecureHttp.isChecked
        ).sanitized()

        val newTokenInput = etPushToken.text.toString().trim()
        val effectiveToken = if (newTokenInput.isNotEmpty()) {
            newTokenInput
        } else {
            MonitorConfigStore.getPushToken(this)
        }

        if ((validateWhenEnabled && candidateConfig.enabled) || validateUrlNow) {
            val check = PushPolicy.validatePushConfig(candidateConfig, effectiveToken)
            if (!check.valid) {
                showToast(check.errorMessage ?: "推送配置无效")
                return false
            }
        }

        MonitorConfigStore.savePushConfig(this, candidateConfig)
        if (newTokenInput.isNotEmpty()) {
            MonitorConfigStore.savePushToken(this, newTokenInput)
            etPushToken.setText("")
        }
        etPushIntervalSec.setText(candidateConfig.intervalSeconds.toString())
        etPushBatchSize.setText(candidateConfig.batchSize.toString())
        etPushHeaderName.setText(candidateConfig.authHeaderName)

        UsagePushManager.syncSchedule(this)
        runInBackground {
            UsageRepository.getInstance(applicationContext)
                .clearCursorFailures(UsageDatabaseHelper.CURSOR_SERVER_PUSH)
            runOnUiIfAlive {
                refreshLiveStatus()
            }
        }
        showToast("推送配置已保存")
        return true
    }

    private fun refreshLiveStatus() {
        val accessibilityEnabled = isUsageAccessibilityEnabled()
        tvAccessibilityStatus.text = if (accessibilityEnabled) {
            "系统无障碍服务状态：已授权并运行"
        } else {
            "系统无障碍服务状态：未授权（需前往系统无障碍开启 CarryBox）"
        }

        val hasTaskerKey = TaskerAuthManager.hasAccessKey(this)
        val taskerKey = TaskerAuthManager.getAccessKey(this)
        tvTaskerKeyStatus.text = if (hasTaskerKey && !taskerKey.isNullOrEmpty()) {
            val suffix = if (taskerKey.length >= 6) taskerKey.takeLast(6) else "****"
            "Tasker 访问密钥状态：已加密保存（尾号 ...$suffix）"
        } else {
            "Tasker 访问密钥状态：未生成"
        }

        tvPushTokenStatus.text = if (MonitorConfigStore.hasPushToken(this)) {
            "Token 状态：已加密保存在本地 Keystore（留空提交将保留原值）"
        } else {
            "Token 状态：未配置"
        }

        runInBackground {
            val summary = UsageRepository.getInstance(applicationContext).getStorageSummary()
            val storageText = buildString {
                append("本地记录总数：").append(summary.totalRecords).append(" 条\n")
                append("Tasker 待读取：").append(summary.pendingTaskerCount)
                    .append(" 条（游标 #").append(summary.taskerCursor.lastSyncedId).append("）\n")
                val latest = summary.latestSnapshot
                if (latest != null) {
                    append("最新快照：").append(latest.appName)
                        .append(" (").append(latest.packageName).append(")\n")
                    append("粗略标题：").append(latest.pageTitle.ifEmpty { "(无/已脱敏过滤)" }).append("\n")
                    append("快照时间：").append(TimeFormatters.toLocalDisplay(latest.timestampMs))
                } else {
                    append("最新快照：暂无")
                }
            }

            val pushCursor = summary.pushCursor
            val pushText = buildString {
                append("推送待同步：").append(summary.pendingPushCount)
                    .append(" 条（已推送游标 #").append(pushCursor.lastSyncedId).append("）\n")
                append("上次成功：").append(TimeFormatters.toLocalDisplay(pushCursor.lastSuccessMs)).append("\n")
                append("连续失败次数：").append(pushCursor.consecutiveFailures)
                if (pushCursor.lastError.isNotEmpty()) {
                    append("\n最近状态/错误：").append(pushCursor.lastError)
                }
            }

            runOnUiIfAlive {
                tvStorageStatus.text = storageText
                tvPushStatus.text = pushText
            }
        }
    }

    private fun runInBackground(task: () -> Unit) {
        if (isFinishing || isDestroyed || bgExecutor.isShutdown) return
        try {
            bgExecutor.execute(task)
        } catch (_: Exception) {
            // Activity is tearing down
        }
    }

    private fun runOnUiIfAlive(action: () -> Unit) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                action()
            }
        }
    }

    private fun isUsageAccessibilityEnabled(): Boolean {
        val manager = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val enabledServices = manager.getEnabledAccessibilityServiceList(AccessibilityEvent.TYPES_ALL_MASK)
        val expectedId = "$packageName/${UsageAccessibilityService::class.java.name}"
        val shortExpectedId = "$packageName/.UsageAccessibilityService"
        return enabledServices.any { service: AccessibilityServiceInfo ->
            service.id == expectedId || service.id == shortExpectedId
        }
    }

    private fun copyTextToClipboard(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
