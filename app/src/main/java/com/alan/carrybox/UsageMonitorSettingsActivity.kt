package com.alan.carrybox

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.alan.carrybox.monitor.CarryBoxConfigDocument
import com.alan.carrybox.monitor.MonitorConfig
import com.alan.carrybox.monitor.MonitorConfigFileEngine
import com.alan.carrybox.monitor.MonitorConfigStore
import com.alan.carrybox.monitor.PushConfig
import com.alan.carrybox.monitor.PushPolicy
import com.alan.carrybox.monitor.StorageSummary
import com.alan.carrybox.monitor.TaskerAuthManager
import com.alan.carrybox.monitor.TimeFormatters
import com.alan.carrybox.monitor.UsageDatabaseHelper
import com.alan.carrybox.monitor.UsagePushManager
import com.alan.carrybox.monitor.UsageRecord
import com.alan.carrybox.monitor.UsageRepository
import com.google.android.material.chip.ChipGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.gson.GsonBuilder
import java.util.concurrent.Executors

/**
 * Native Android settings & diagnostics screen for:
 * 1. Foreground monitoring authorization, start/stop toggle, throttling/retention settings
 * 2. Tasker local incremental query toggle and cursor management (no access key required)
 * 3. Active server push configuration (off by default, optional Header/Token), manual push, and retry status
 * 4. Recent local records preview (adjustable count, default 10, structured card & raw JSON views)
 */
class UsageMonitorSettingsActivity : AppCompatActivity() {

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val prettyGson = GsonBuilder().setPrettyPrinting().create()

    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var btnOpenAccessibilitySettings: Button
    private lateinit var switchMonitoringEnabled: SwitchMaterial
    private lateinit var tvStorageStatus: TextView
    private lateinit var tvConfigFilePath: TextView
    private lateinit var etThrottleMs: EditText
    private lateinit var etDedupeMs: EditText
    private lateinit var etMaxRecords: EditText
    private lateinit var etRetentionDays: EditText
    private lateinit var cbFilterEmptyTitle: CheckBox
    private lateinit var btnSaveMonitorConfig: Button
    private lateinit var btnRefreshStatus: Button
    private lateinit var btnClearLocalRecords: Button

    private lateinit var switchTaskerEnabled: SwitchMaterial
    private lateinit var btnResetTaskerCursor: Button

    private lateinit var switchPushEnabled: SwitchMaterial
    private lateinit var etPushUrl: EditText
    private lateinit var cbAllowInsecureHttp: CheckBox
    private lateinit var etPushHeaderName: EditText
    private lateinit var etPushHeaderPrefix: EditText
    private lateinit var etPushToken: EditText
    private lateinit var etPushTokenFile: EditText
    private lateinit var tvPushTokenStatus: TextView
    private lateinit var etPushIntervalSec: EditText
    private lateinit var etPushBatchSize: EditText
    private lateinit var tvPushStatus: TextView
    private lateinit var btnSavePushConfig: Button
    private lateinit var btnPushNow: Button
    private lateinit var btnClearPushToken: Button
    private lateinit var btnResetPushCursor: Button

    private lateinit var tvPreviewMeta: TextView
    private lateinit var chipGroupPreviewLimit: ChipGroup
    private lateinit var switchPreviewJsonMode: SwitchMaterial
    private lateinit var btnRefreshPreview: Button
    private lateinit var tvPreviewEmpty: TextView
    private lateinit var llRecentRecordsContainer: LinearLayout
    private lateinit var llPreviewJsonContainer: LinearLayout
    private lateinit var btnCopyPreviewJson: Button
    private lateinit var tvPreviewJson: TextView

    private var bindingUi = false
    private var previewLimit: Int = MonitorConfigStore.DEFAULT_PREVIEW_LIMIT
    private var showRawJsonPreview: Boolean = false
    private var lastBoundConfigDoc: CarryBoxConfigDocument? = null
    private var lastLoadedSummary: StorageSummary? = null
    private var lastLoadedRecentRecords: List<UsageRecord> = emptyList()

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
        val latestDoc = MonitorConfigStore.loadConfigDocument(this)
        if (lastBoundConfigDoc != null && latestDoc != lastBoundConfigDoc) {
            loadSavedConfigIntoFields(latestDoc)
        }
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
        tvConfigFilePath = findViewById(R.id.tv_config_file_path)
        etThrottleMs = findViewById(R.id.et_throttle_ms)
        etDedupeMs = findViewById(R.id.et_dedupe_ms)
        etMaxRecords = findViewById(R.id.et_max_records)
        etRetentionDays = findViewById(R.id.et_retention_days)
        cbFilterEmptyTitle = findViewById(R.id.cb_filter_empty_title)
        btnSaveMonitorConfig = findViewById(R.id.btn_save_monitor_config)
        btnRefreshStatus = findViewById(R.id.btn_refresh_status)
        btnClearLocalRecords = findViewById(R.id.btn_clear_local_records)

        switchTaskerEnabled = findViewById(R.id.switch_tasker_enabled)
        btnResetTaskerCursor = findViewById(R.id.btn_reset_tasker_cursor)

        switchPushEnabled = findViewById(R.id.switch_push_enabled)
        etPushUrl = findViewById(R.id.et_push_url)
        cbAllowInsecureHttp = findViewById(R.id.cb_allow_insecure_http)
        etPushHeaderName = findViewById(R.id.et_push_header_name)
        etPushHeaderPrefix = findViewById(R.id.et_push_header_prefix)
        etPushToken = findViewById(R.id.et_push_token)
        etPushTokenFile = findViewById(R.id.et_push_token_file)
        tvPushTokenStatus = findViewById(R.id.tv_push_token_status)
        etPushIntervalSec = findViewById(R.id.et_push_interval_sec)
        etPushBatchSize = findViewById(R.id.et_push_batch_size)
        tvPushStatus = findViewById(R.id.tv_push_status)
        btnSavePushConfig = findViewById(R.id.btn_save_push_config)
        btnPushNow = findViewById(R.id.btn_push_now)
        btnClearPushToken = findViewById(R.id.btn_clear_push_token)
        btnResetPushCursor = findViewById(R.id.btn_reset_push_cursor)

        tvPreviewMeta = findViewById(R.id.tv_preview_meta)
        chipGroupPreviewLimit = findViewById(R.id.chip_group_preview_limit)
        switchPreviewJsonMode = findViewById(R.id.switch_preview_json_mode)
        btnRefreshPreview = findViewById(R.id.btn_refresh_preview)
        tvPreviewEmpty = findViewById(R.id.tv_preview_empty)
        llRecentRecordsContainer = findViewById(R.id.ll_recent_records_container)
        llPreviewJsonContainer = findViewById(R.id.ll_preview_json_container)
        btnCopyPreviewJson = findViewById(R.id.btn_copy_preview_json)
        tvPreviewJson = findViewById(R.id.tv_preview_json)
    }

    private fun loadSavedConfigIntoFields(
        doc: CarryBoxConfigDocument = MonitorConfigStore.loadConfigDocument(this)
    ) {
        bindingUi = true
        try {
            val monitorConfig = doc.monitor
            switchMonitoringEnabled.isChecked = monitorConfig.monitoringEnabled
            etThrottleMs.setText(monitorConfig.throttleMs.toString())
            etDedupeMs.setText(monitorConfig.dedupeWindowMs.toString())
            etMaxRecords.setText(monitorConfig.maxRecords.toString())
            etRetentionDays.setText(monitorConfig.retentionDays.toString())
            cbFilterEmptyTitle.isChecked = monitorConfig.filterEmptyTitle

            switchTaskerEnabled.isChecked = TaskerAuthManager.isTaskerQueryEnabled(this)

            val pushDoc = doc.push
            switchPushEnabled.isChecked = pushDoc.enabled
            etPushUrl.setText(pushDoc.endpointUrl)
            cbAllowInsecureHttp.isChecked = pushDoc.allowInsecureHttp
            etPushHeaderName.setText(pushDoc.authHeaderName)
            etPushHeaderPrefix.setText(pushDoc.authHeaderPrefix)
            etPushToken.setText(pushDoc.authToken)
            etPushTokenFile.setText(pushDoc.authTokenFile)
            etPushIntervalSec.setText(pushDoc.intervalSeconds.toString())
            etPushBatchSize.setText(pushDoc.batchSize.toString())

            previewLimit = doc.previewLimit
            chipGroupPreviewLimit.check(chipIdForLimit(previewLimit))
            switchPreviewJsonMode.isChecked = showRawJsonPreview
            lastBoundConfigDoc = doc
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
            lastBoundConfigDoc = MonitorConfigStore.loadConfigDocument(this)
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
            lastBoundConfigDoc = MonitorConfigStore.loadConfigDocument(this)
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
            val reloaded = MonitorConfigStore.reloadFromDisk(this)
            loadSavedConfigIntoFields(reloaded)
            UsagePushManager.syncSchedule(this)
            refreshLiveStatus()
            showToast("已重新加载本地配置并刷新状态")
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
            TaskerAuthManager.setTaskerQueryEnabled(this, isChecked)
            showToast(if (isChecked) "已启用 Tasker 本地读取" else "已关闭 Tasker 本地读取")
            refreshLiveStatus()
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
                lastBoundConfigDoc = MonitorConfigStore.loadConfigDocument(this)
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
            etPushTokenFile.setText("")
            lastBoundConfigDoc = MonitorConfigStore.loadConfigDocument(this)
            showToast("已清除本地保存的推送 Token 与 Token 文件路径")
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

        chipGroupPreviewLimit.setOnCheckedStateChangeListener { _, checkedIds ->
            if (bindingUi) return@setOnCheckedStateChangeListener
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val newLimit = limitForChipId(checkedId)
            if (newLimit != previewLimit) {
                previewLimit = newLimit
                MonitorConfigStore.setPreviewLimit(this, newLimit)
                lastBoundConfigDoc = MonitorConfigStore.loadConfigDocument(this)
                refreshLiveStatus()
            }
        }

        switchPreviewJsonMode.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUi) return@setOnCheckedChangeListener
            showRawJsonPreview = isChecked
            renderRecentPreview(lastLoadedSummary, lastLoadedRecentRecords)
        }

        btnRefreshPreview.setOnClickListener {
            refreshLiveStatus()
            showToast("已刷新最近 $previewLimit 条预览")
        }

        btnCopyPreviewJson.setOnClickListener {
            val jsonText = tvPreviewJson.text?.toString().orEmpty()
            if (jsonText.isEmpty()) {
                showToast("当前没有可复制的记录")
            } else {
                copyPlainText("CarryBox Recent Records JSON", jsonText)
                showToast("已复制当前预览 JSON")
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
            authHeaderName = etPushHeaderName.text.toString().trim(),
            authHeaderPrefix = etPushHeaderPrefix.text.toString(),
            authTokenFile = etPushTokenFile.text.toString().trim(),
            intervalSeconds = etPushIntervalSec.text.toString().trim().toIntOrNull()
                ?: PushConfig.DEFAULT_INTERVAL_SECONDS,
            batchSize = etPushBatchSize.text.toString().trim().toIntOrNull()
                ?: PushConfig.DEFAULT_BATCH_SIZE,
            allowInsecureHttp = cbAllowInsecureHttp.isChecked
        ).sanitized()

        val tokenInput = etPushToken.text.toString().trim()
        val effectiveToken = if (candidateConfig.authTokenFile.isNotEmpty()) {
            MonitorConfigFileEngine.readTextFileSafely(candidateConfig.authTokenFile, 64 * 1024L)
                ?.trim()
                ?.ifEmpty { null }
                ?: tokenInput.ifEmpty { null }
        } else {
            tokenInput.ifEmpty { null }
        }

        if ((validateWhenEnabled && candidateConfig.enabled) || validateUrlNow) {
            val check = PushPolicy.validatePushConfig(candidateConfig, effectiveToken)
            if (!check.valid) {
                showToast(check.errorMessage ?: "推送配置无效")
                return false
            }
        }

        MonitorConfigStore.savePushConfig(this, candidateConfig)
        MonitorConfigStore.savePushToken(this, tokenInput)
        lastBoundConfigDoc = MonitorConfigStore.loadConfigDocument(this)
        etPushIntervalSec.setText(candidateConfig.intervalSeconds.toString())
        etPushBatchSize.setText(candidateConfig.batchSize.toString())
        etPushHeaderName.setText(candidateConfig.authHeaderName)
        etPushTokenFile.setText(candidateConfig.authTokenFile)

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

        tvConfigFilePath.text = "配置文件路径：${MonitorConfigStore.getActiveConfigFilePath(this)}"

        val currentPushConfig = MonitorConfigStore.getPushConfig(this)
        val inlineToken = MonitorConfigStore.getInlinePushToken(this)
        val effectiveToken = MonitorConfigStore.getPushToken(this)
        val headerName = currentPushConfig.authHeaderName.ifBlank { PushConfig.DEFAULT_AUTH_HEADER_NAME }
        val tokenFromFile = currentPushConfig.authTokenFile.isNotEmpty() &&
            !MonitorConfigFileEngine.readTextFileSafely(currentPushConfig.authTokenFile, 64 * 1024L)
                ?.trim()
                .isNullOrEmpty()

        tvPushTokenStatus.text = when {
            tokenFromFile ->
                "可选 Header/Token 状态：已从 authTokenFile 读取（请求将附带 $headerName 头）"
            !effectiveToken.isNullOrEmpty() && currentPushConfig.authTokenFile.isNotEmpty() ->
                "可选 Header/Token 状态：Token 文件暂不可读或为空，已回退使用内联 Token（附带 $headerName 头）"
            !effectiveToken.isNullOrEmpty() && inlineToken.isNotEmpty() ->
                "可选 Header/Token 状态：已配置内联 Token（请求将附带 $headerName 头）"
            currentPushConfig.authTokenFile.isNotEmpty() ->
                "可选 Header/Token 状态：已配置 authTokenFile 但文件不存在或为空（暂不附带认证头）"
            else ->
                "可选 Header/Token 状态：未配置（留空可直接发送请求，不附带认证头）"
        }

        val limitSnapshot = previewLimit
        runInBackground {
            val repo = UsageRepository.getInstance(applicationContext)
            val summary = repo.getStorageSummary()
            val recentRecords = repo.getRecentRecords(limitSnapshot)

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
                lastLoadedSummary = summary
                lastLoadedRecentRecords = recentRecords
                renderRecentPreview(summary, recentRecords)
            }
        }
    }

    private fun renderRecentPreview(summary: StorageSummary?, records: List<UsageRecord>) {
        val total = summary?.totalRecords ?: records.size.toLong()
        tvPreviewMeta.text = if (records.isEmpty()) {
            "本地共 $total 条记录（当前预览上限 $previewLimit 条，按时间倒序）"
        } else {
            "展示最新 ${records.size} 条 / 本地共 $total 条（按时间倒序，点击单条可看完整 JSON）"
        }

        if (records.isEmpty()) {
            tvPreviewEmpty.visibility = View.VISIBLE
            llRecentRecordsContainer.visibility = View.GONE
            llPreviewJsonContainer.visibility = View.GONE
            llRecentRecordsContainer.removeAllViews()
            tvPreviewJson.text = ""
            return
        }

        tvPreviewEmpty.visibility = View.GONE

        if (showRawJsonPreview) {
            llRecentRecordsContainer.visibility = View.GONE
            llPreviewJsonContainer.visibility = View.VISIBLE
            tvPreviewJson.text = prettyGson.toJson(records)
            return
        }

        llPreviewJsonContainer.visibility = View.GONE
        llRecentRecordsContainer.visibility = View.VISIBLE
        llRecentRecordsContainer.removeAllViews()

        val pushSyncedId = summary?.pushCursor?.lastSyncedId ?: 0L
        val taskerSyncedId = summary?.taskerCursor?.lastSyncedId ?: 0L
        val inflater = LayoutInflater.from(this)

        for (record in records) {
            val itemView = inflater.inflate(R.layout.item_recent_usage_record, llRecentRecordsContainer, false)
            val tvId = itemView.findViewById<TextView>(R.id.tv_item_id)
            val tvApp = itemView.findViewById<TextView>(R.id.tv_item_app_name)
            val tvTime = itemView.findViewById<TextView>(R.id.tv_item_time)
            val tvTitle = itemView.findViewById<TextView>(R.id.tv_item_title)
            val tvPackage = itemView.findViewById<TextView>(R.id.tv_item_package)
            val tvSync = itemView.findViewById<TextView>(R.id.tv_item_sync_status)

            tvId.text = "#${record.id}"
            tvApp.text = record.appName.ifBlank { record.packageName }
            tvTime.text = TimeFormatters.toLocalDisplay(record.timestampMs)
            tvTitle.text = if (record.pageTitle.isNotBlank()) {
                "标题：${record.pageTitle}"
            } else {
                "标题：(无标题 / 已脱敏过滤)"
            }
            tvPackage.text = record.packageName

            val pushLabel = if (record.id <= pushSyncedId) "已推送" else "待推送"
            val taskerLabel = if (record.id <= taskerSyncedId) "已读" else "待读"
            tvSync.text = "推送：$pushLabel · Tasker：$taskerLabel · 来源：${record.source}"

            itemView.setOnClickListener {
                showRecordDetailDialog(record, pushLabel, taskerLabel)
            }
            llRecentRecordsContainer.addView(itemView)
        }
    }

    private fun showRecordDetailDialog(record: UsageRecord, pushLabel: String, taskerLabel: String) {
        val json = prettyGson.toJson(record)
        val detailMessage = buildString {
            append("记录 ID：#").append(record.id).append("\n")
            append("应用名称：").append(record.appName).append("\n")
            append("应用包名：").append(record.packageName).append("\n")
            append("粗略标题：").append(record.pageTitle.ifBlank { "(无标题 / 已脱敏过滤)" }).append("\n")
            append("本地时间：").append(TimeFormatters.toLocalDisplay(record.timestampMs)).append("\n")
            append("同步状态：推送 ").append(pushLabel).append(" / Tasker ").append(taskerLabel).append("\n\n")
            append("原始 JSON：\n").append(json)
        }

        AlertDialog.Builder(this)
            .setTitle("记录详情 #${record.id}")
            .setMessage(detailMessage)
            .setPositiveButton("复制 JSON") { _, _ ->
                copyPlainText("CarryBox Record #${record.id}", json)
                showToast("已复制记录 #${record.id} JSON")
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun chipIdForLimit(limit: Int): Int {
        return when {
            limit <= 5 -> R.id.chip_preview_5
            limit <= 10 -> R.id.chip_preview_10
            limit <= 20 -> R.id.chip_preview_20
            else -> R.id.chip_preview_50
        }
    }

    private fun limitForChipId(chipId: Int): Int {
        return when (chipId) {
            R.id.chip_preview_5 -> 5
            R.id.chip_preview_20 -> 20
            R.id.chip_preview_50 -> 50
            else -> 10
        }
    }

    private fun copyPlainText(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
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

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
