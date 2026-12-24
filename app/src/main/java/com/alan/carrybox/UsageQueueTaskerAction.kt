package com.alan.carrybox

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.util.Locale
import com.alan.carrybox.monitor.LatestUsageSnapshot
import com.alan.carrybox.monitor.TaskerAuthManager
import com.alan.carrybox.monitor.UsageDatabaseHelper
import com.alan.carrybox.monitor.UsageRecord
import com.alan.carrybox.monitor.UsageRepository
import com.google.gson.Gson
import com.joaomgcd.taskerpluginlibrary.action.TaskerPluginRunnerAction
import com.joaomgcd.taskerpluginlibrary.config.TaskerPluginConfig
import com.joaomgcd.taskerpluginlibrary.config.TaskerPluginConfigHelper
import com.joaomgcd.taskerpluginlibrary.input.TaskerInput
import com.joaomgcd.taskerpluginlibrary.input.TaskerInputField
import com.joaomgcd.taskerpluginlibrary.input.TaskerInputRoot
import com.joaomgcd.taskerpluginlibrary.output.TaskerOutputObject
import com.joaomgcd.taskerpluginlibrary.output.TaskerOutputVariable
import com.joaomgcd.taskerpluginlibrary.runner.TaskerPluginResult
import com.joaomgcd.taskerpluginlibrary.runner.TaskerPluginResultErrorWithOutput
import com.joaomgcd.taskerpluginlibrary.runner.TaskerPluginResultSucess

/**
 * Authenticated Tasker plugin action for querying local foreground usage snapshot,
 * reading pending unsynced history records, and acknowledging synced cursor progress.
 */
@TaskerInputRoot
class UsageQueueTaskerInput @JvmOverloads constructor(
    @field:TaskerInputField("mode", labelResIdName = "tasker_in_mode")
    var mode: String? = UsageQueueMode.LATEST_AND_PENDING,
    @field:TaskerInputField("limit", labelResIdName = "tasker_in_limit")
    var limit: String? = "50",
    @field:TaskerInputField("markSynced", labelResIdName = "tasker_in_mark_synced")
    var markSynced: String? = "false",
    @field:TaskerInputField("ackUpToId", labelResIdName = "tasker_in_ack_up_to_id")
    var ackUpToId: String? = "",
    @field:TaskerInputField("accessKey", labelResIdName = "tasker_in_access_key")
    var accessKey: String? = ""
)

object UsageQueueMode {
    const val LATEST = "latest"
    const val PENDING = "pending"
    const val LATEST_AND_PENDING = "latest_and_pending"
    const val ACK = "ack"

    val ALL = listOf(LATEST_AND_PENDING, LATEST, PENDING, ACK)

    fun normalize(raw: String?): String {
        val lower = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return when (lower) {
            LATEST, PENDING, LATEST_AND_PENDING, ACK -> lower
            else -> LATEST_AND_PENDING
        }
    }
}

@TaskerOutputObject
class UsageQueueTaskerOutput(
    @get:TaskerOutputVariable(
        "cb_json",
        labelResIdName = "tasker_out_cb_json",
        htmlLabelResIdName = "tasker_out_cb_json_html"
    )
    var json: String?,
    @get:TaskerOutputVariable(
        "cb_latest_package",
        labelResIdName = "tasker_out_cb_latest_package",
        htmlLabelResIdName = "tasker_out_cb_latest_package_html"
    )
    var latestPackage: String?,
    @get:TaskerOutputVariable(
        "cb_latest_app",
        labelResIdName = "tasker_out_cb_latest_app",
        htmlLabelResIdName = "tasker_out_cb_latest_app_html"
    )
    var latestApp: String?,
    @get:TaskerOutputVariable(
        "cb_latest_title",
        labelResIdName = "tasker_out_cb_latest_title",
        htmlLabelResIdName = "tasker_out_cb_latest_title_html"
    )
    var latestTitle: String?,
    @get:TaskerOutputVariable(
        "cb_latest_ts",
        labelResIdName = "tasker_out_cb_latest_ts",
        htmlLabelResIdName = "tasker_out_cb_latest_ts_html"
    )
    var latestTs: String?,
    @get:TaskerOutputVariable(
        "cb_records_json",
        labelResIdName = "tasker_out_cb_records_json",
        htmlLabelResIdName = "tasker_out_cb_records_json_html"
    )
    var recordsJson: String?,
    @get:TaskerOutputVariable(
        "cb_pending_count",
        labelResIdName = "tasker_out_cb_pending_count",
        htmlLabelResIdName = "tasker_out_cb_pending_count_html"
    )
    var pendingCount: String?,
    @get:TaskerOutputVariable(
        "cb_max_id",
        labelResIdName = "tasker_out_cb_max_id",
        htmlLabelResIdName = "tasker_out_cb_max_id_html"
    )
    var maxId: String?,
    @get:TaskerOutputVariable(
        "cb_cursor_id",
        labelResIdName = "tasker_out_cb_cursor_id",
        htmlLabelResIdName = "tasker_out_cb_cursor_id_html"
    )
    var cursorId: String?
)

data class UsageQueueResponseEnvelope(
    val ok: Boolean,
    val mode: String,
    val latest: LatestUsageSnapshot?,
    val pendingCount: Long,
    val returnedCount: Int,
    val maxRecordId: Long,
    val taskerCursorId: Long,
    val markedSynced: Boolean,
    val records: List<UsageRecord>
)

class UsageQueueTaskerHelper(config: TaskerPluginConfig<UsageQueueTaskerInput>) :
    TaskerPluginConfigHelper<UsageQueueTaskerInput, UsageQueueTaskerOutput, UsageQueueTaskerRunner>(config) {

    override val inputClass: Class<UsageQueueTaskerInput> = UsageQueueTaskerInput::class.java
    override val outputClass: Class<UsageQueueTaskerOutput> = UsageQueueTaskerOutput::class.java
    override val runnerClass: Class<UsageQueueTaskerRunner> = UsageQueueTaskerRunner::class.java

    override fun addToStringBlurb(input: TaskerInput<UsageQueueTaskerInput>, blurbBuilder: StringBuilder) {
        val mode = UsageQueueMode.normalize(input.regular.mode)
        val limit = input.regular.limit?.trim().orEmpty().ifEmpty { "50" }
        val markSynced = input.regular.markSynced?.trim().orEmpty()
        val ackId = input.regular.ackUpToId?.trim().orEmpty()
        blurbBuilder.append("Mode: $mode")
        if (mode == UsageQueueMode.ACK) {
            blurbBuilder.append(", ackUpToId: ${ackId.ifEmpty { "(not set)" }}")
        } else if (mode != UsageQueueMode.LATEST) {
            blurbBuilder.append(", limit: $limit, autoAck: $markSynced")
        }
        val keyPresent = !input.regular.accessKey.isNullOrBlank()
        blurbBuilder.append(if (keyPresent) " [Key Configured]" else " [Missing Key]")
    }
}

class UsageQueueTaskerRunner :
    TaskerPluginRunnerAction<UsageQueueTaskerInput, UsageQueueTaskerOutput>() {

    private val gson = Gson()

    override fun run(
        context: Context,
        input: TaskerInput<UsageQueueTaskerInput>
    ): TaskerPluginResult<UsageQueueTaskerOutput> {
        // Strict authentication check: never expose usage records without explicit opt-in & valid key
        if (!TaskerAuthManager.verifyRequest(context, input.regular.accessKey)) {
            return TaskerPluginResultErrorWithOutput(
                401,
                "未授权：请在 CarryBox 启用 Tasker 鉴权查询并在动作中传入有效的访问密钥"
            )
        }

        return try {
            val repo = UsageRepository.getInstance(context)
            val mode = UsageQueueMode.normalize(input.regular.mode)
            val limit = input.regular.limit?.trim()?.toIntOrNull()?.coerceIn(1, 200) ?: 50
            val autoAck = parseBooleanFlag(input.regular.markSynced)
            val explicitAckId = input.regular.ackUpToId?.trim()?.toLongOrNull()

            var markedSynced = false
            var records: List<UsageRecord> = emptyList()
            var maxRecordId = 0L

            when (mode) {
                UsageQueueMode.ACK -> {
                    if (explicitAckId == null || explicitAckId <= 0L) {
                        return TaskerPluginResultErrorWithOutput(
                            400,
                            "ack 模式需要提供大于 0 的 ackUpToId（例如上一动作返回的 %cb_max_id）"
                        )
                    }
                    repo.advanceCursorSuccess(
                        UsageDatabaseHelper.CURSOR_TASKER,
                        explicitAckId,
                        System.currentTimeMillis()
                    )
                    markedSynced = true
                    maxRecordId = explicitAckId
                }

                UsageQueueMode.LATEST -> {
                    if (explicitAckId != null && explicitAckId > 0L) {
                        repo.advanceCursorSuccess(
                            UsageDatabaseHelper.CURSOR_TASKER,
                            explicitAckId,
                            System.currentTimeMillis()
                        )
                        markedSynced = true
                    }
                }

                UsageQueueMode.PENDING, UsageQueueMode.LATEST_AND_PENDING -> {
                    if (explicitAckId != null && explicitAckId > 0L) {
                        repo.advanceCursorSuccess(
                            UsageDatabaseHelper.CURSOR_TASKER,
                            explicitAckId,
                            System.currentTimeMillis()
                        )
                        markedSynced = true
                    }
                    records = repo.getPendingRecords(UsageDatabaseHelper.CURSOR_TASKER, limit)
                    maxRecordId = records.lastOrNull()?.id ?: 0L
                    if (autoAck && maxRecordId > 0L) {
                        repo.advanceCursorSuccess(
                            UsageDatabaseHelper.CURSOR_TASKER,
                            maxRecordId,
                            System.currentTimeMillis()
                        )
                        markedSynced = true
                    }
                }
            }

            val latest = repo.getLatestSnapshot()
            val cursorAfter = repo.getCursorStatus(UsageDatabaseHelper.CURSOR_TASKER).lastSyncedId
            val remainingPending = repo.countPendingRecords(UsageDatabaseHelper.CURSOR_TASKER)

            val envelope = UsageQueueResponseEnvelope(
                ok = true,
                mode = mode,
                latest = latest,
                pendingCount = remainingPending,
                returnedCount = records.size,
                maxRecordId = maxRecordId,
                taskerCursorId = cursorAfter,
                markedSynced = markedSynced,
                records = records
            )

            val output = UsageQueueTaskerOutput(
                json = gson.toJson(envelope),
                latestPackage = latest?.packageName ?: "",
                latestApp = latest?.appName ?: "",
                latestTitle = latest?.pageTitle ?: "",
                latestTs = latest?.timestampMs?.toString() ?: "0",
                recordsJson = gson.toJson(records),
                pendingCount = remainingPending.toString(),
                maxId = maxRecordId.toString(),
                cursorId = cursorAfter.toString()
            )
            TaskerPluginResultSucess(output)
        } catch (e: Exception) {
            TaskerPluginResultErrorWithOutput(
                500,
                "读取本地使用记录失败: ${e.javaClass.simpleName}"
            )
        }
    }

    private fun parseBooleanFlag(raw: String?): Boolean {
        val v = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return v == "true" || v == "1" || v == "yes"
    }
}

class ActivityConfigUsageQueueTaskerAction :
    Activity(), TaskerPluginConfig<UsageQueueTaskerInput> {

    override val context: Context
        get() = applicationContext

    private val taskerHelper by lazy { UsageQueueTaskerHelper(this) }

    private var selectedMode: String = UsageQueueMode.LATEST_AND_PENDING
    private var selectedLimit: String = "50"
    private var selectedMarkSynced: String = "false"
    private var selectedAckUpToId: String = ""
    private var selectedAccessKey: String = ""

    override val inputForTasker: TaskerInput<UsageQueueTaskerInput>
        get() = TaskerInput(
            UsageQueueTaskerInput(
                mode = selectedMode,
                limit = selectedLimit,
                markSynced = selectedMarkSynced,
                ackUpToId = selectedAckUpToId,
                accessKey = selectedAccessKey
            )
        )

    override fun assignFromInput(input: TaskerInput<UsageQueueTaskerInput>) {
        selectedMode = UsageQueueMode.normalize(input.regular.mode)
        selectedLimit = input.regular.limit?.trim().orEmpty().ifEmpty { "50" }
        selectedMarkSynced = input.regular.markSynced?.trim().orEmpty().ifEmpty { "false" }
        selectedAckUpToId = input.regular.ackUpToId?.trim().orEmpty()
        selectedAccessKey = input.regular.accessKey?.trim().orEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        taskerHelper.onCreate()
        showConfigDialog()
    }

    private fun showConfigDialog() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val modeLabel = TextView(this).apply { text = "查询模式 (mode)" }
        val modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ActivityConfigUsageQueueTaskerAction,
                android.R.layout.simple_spinner_dropdown_item,
                UsageQueueMode.ALL
            )
            val idx = UsageQueueMode.ALL.indexOf(selectedMode).coerceAtLeast(0)
            setSelection(idx)
        }

        val limitLabel = TextView(this).apply { text = "最多返回条数 (1-200)" }
        val limitInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "50"
            setText(selectedLimit)
        }

        val autoAckCheckbox = CheckBox(this).apply {
            text = "读取后立即标记已同步 (建议仅在不需要重试时勾选)"
            isChecked = selectedMarkSynced.equals("true", ignoreCase = true) || selectedMarkSynced == "1"
        }

        val ackIdLabel = TextView(this).apply { text = "指定确认游标 ID (ack 模式必填，支持 %cb_max_id)" }
        val ackIdInput = EditText(this).apply {
            hint = "例如 %cb_max_id"
            setText(selectedAckUpToId)
        }

        val keyLabel = TextView(this).apply {
            text = "CarryBox Tasker 访问密钥 (必填，可使用 Tasker 变量如 %CARRYBOX_KEY)"
        }
        val keyInput = EditText(this).apply {
            hint = "在 CarryBox 设置页生成并粘贴"
            setText(selectedAccessKey)
        }

        container.addView(modeLabel)
        container.addView(modeSpinner)
        container.addView(limitLabel)
        container.addView(limitInput)
        container.addView(autoAckCheckbox)
        container.addView(ackIdLabel)
        container.addView(ackIdInput)
        container.addView(keyLabel)
        container.addView(keyInput)

        val scrollView = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("CarryBox 本地使用记录查询")
            .setView(scrollView)
            .setCancelable(false)
            .setPositiveButton("保存") { _, _ ->
                selectedMode = UsageQueueMode.ALL[modeSpinner.selectedItemPosition]
                selectedLimit = limitInput.text.toString().trim().ifEmpty { "50" }
                selectedMarkSynced = if (autoAckCheckbox.isChecked) "true" else "false"
                selectedAckUpToId = ackIdInput.text.toString().trim()
                selectedAccessKey = keyInput.text.toString().trim()
                taskerHelper.finishForTasker()
            }
            .setNegativeButton("取消") { _, _ ->
                setResult(RESULT_CANCELED)
                finish()
            }
            .show()
    }
}
