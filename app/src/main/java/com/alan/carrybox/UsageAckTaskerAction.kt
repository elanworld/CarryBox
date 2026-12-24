package com.alan.carrybox

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.alan.carrybox.monitor.TaskerAuthManager
import com.alan.carrybox.monitor.UsageDatabaseHelper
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
 * Dedicated standalone Tasker plugin action to mark local usage history records as synced
 * up to a specific record ID (typically %cb_max_id returned by UsageQueueTaskerAction).
 */
@TaskerInputRoot
class UsageAckTaskerInput @JvmOverloads constructor(
    @field:TaskerInputField("ackUpToId", labelResIdName = "tasker_in_ack_up_to_id")
    var ackUpToId: String? = "",
    @field:TaskerInputField("accessKey", labelResIdName = "tasker_in_access_key")
    var accessKey: String? = ""
)

@TaskerOutputObject
class UsageAckTaskerOutput(
    @get:TaskerOutputVariable(
        "cb_json",
        labelResIdName = "tasker_out_cb_json",
        htmlLabelResIdName = "tasker_out_cb_json_html"
    )
    var json: String?,
    @get:TaskerOutputVariable(
        "cb_cursor_id",
        labelResIdName = "tasker_out_cb_cursor_id",
        htmlLabelResIdName = "tasker_out_cb_cursor_id_html"
    )
    var cursorId: String?,
    @get:TaskerOutputVariable(
        "cb_pending_count",
        labelResIdName = "tasker_out_cb_pending_count",
        htmlLabelResIdName = "tasker_out_cb_pending_count_html"
    )
    var pendingCount: String?
)

data class UsageAckResponseEnvelope(
    val ok: Boolean,
    val ackedUpToId: Long,
    val taskerCursorId: Long,
    val pendingCount: Long
)

class UsageAckTaskerHelper(config: TaskerPluginConfig<UsageAckTaskerInput>) :
    TaskerPluginConfigHelper<UsageAckTaskerInput, UsageAckTaskerOutput, UsageAckTaskerRunner>(config) {

    override val inputClass: Class<UsageAckTaskerInput> = UsageAckTaskerInput::class.java
    override val outputClass: Class<UsageAckTaskerOutput> = UsageAckTaskerOutput::class.java
    override val runnerClass: Class<UsageAckTaskerRunner> = UsageAckTaskerRunner::class.java

    override fun addToStringBlurb(input: TaskerInput<UsageAckTaskerInput>, blurbBuilder: StringBuilder) {
        val ackId = input.regular.ackUpToId?.trim().orEmpty().ifEmpty { "(not set)" }
        val keyPresent = !input.regular.accessKey.isNullOrBlank()
        blurbBuilder.append("Mark synced up to ID: $ackId")
        blurbBuilder.append(if (keyPresent) " [Key Configured]" else " [Missing Key]")
    }
}

class UsageAckTaskerRunner :
    TaskerPluginRunnerAction<UsageAckTaskerInput, UsageAckTaskerOutput>() {

    private val gson = Gson()

    override fun run(
        context: Context,
        input: TaskerInput<UsageAckTaskerInput>
    ): TaskerPluginResult<UsageAckTaskerOutput> {
        if (!TaskerAuthManager.verifyRequest(context, input.regular.accessKey)) {
            return TaskerPluginResultErrorWithOutput(
                401,
                "未授权：请在 CarryBox 启用 Tasker 鉴权查询并在动作中传入有效的访问密钥"
            )
        }

        val ackUpToId = input.regular.ackUpToId?.trim()?.toLongOrNull()
        if (ackUpToId == null || ackUpToId <= 0L) {
            return TaskerPluginResultErrorWithOutput(
                400,
                "请传入大于 0 的同步截止记录 ID（例如上一步查询返回的 %cb_max_id）"
            )
        }

        return try {
            val repo = UsageRepository.getInstance(context)
            val newCursorId = repo.advanceCursorSuccess(
                UsageDatabaseHelper.CURSOR_TASKER,
                ackUpToId,
                System.currentTimeMillis()
            )
            val remaining = repo.countPendingRecords(UsageDatabaseHelper.CURSOR_TASKER)

            val envelope = UsageAckResponseEnvelope(
                ok = true,
                ackedUpToId = ackUpToId,
                taskerCursorId = newCursorId,
                pendingCount = remaining
            )

            TaskerPluginResultSucess(
                UsageAckTaskerOutput(
                    json = gson.toJson(envelope),
                    cursorId = newCursorId.toString(),
                    pendingCount = remaining.toString()
                )
            )
        } catch (e: Exception) {
            TaskerPluginResultErrorWithOutput(
                500,
                "更新同步游标失败: ${e.javaClass.simpleName}"
            )
        }
    }
}

class ActivityConfigUsageAckTaskerAction :
    Activity(), TaskerPluginConfig<UsageAckTaskerInput> {

    override val context: Context
        get() = applicationContext

    private val taskerHelper by lazy { UsageAckTaskerHelper(this) }

    private var selectedAckUpToId: String = "%cb_max_id"
    private var selectedAccessKey: String = ""

    override val inputForTasker: TaskerInput<UsageAckTaskerInput>
        get() = TaskerInput(
            UsageAckTaskerInput(
                ackUpToId = selectedAckUpToId,
                accessKey = selectedAccessKey
            )
        )

    override fun assignFromInput(input: TaskerInput<UsageAckTaskerInput>) {
        selectedAckUpToId = input.regular.ackUpToId?.trim().orEmpty().ifEmpty { "%cb_max_id" }
        selectedAccessKey = input.regular.accessKey?.trim().orEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        taskerHelper.onCreate()

        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val ackLabel = TextView(this).apply {
            text = "标记已同步截止记录 ID（通常填 %cb_max_id）"
        }
        val ackInput = EditText(this).apply {
            hint = "%cb_max_id"
            setText(selectedAckUpToId)
        }

        val keyLabel = TextView(this).apply {
            text = "CarryBox Tasker 访问密钥（支持 Tasker 变量如 %CARRYBOX_KEY）"
        }
        val keyInput = EditText(this).apply {
            hint = "在 CarryBox 前台监控设置页生成"
            setText(selectedAccessKey)
        }

        container.addView(ackLabel)
        container.addView(ackInput)
        container.addView(keyLabel)
        container.addView(keyInput)

        AlertDialog.Builder(this)
            .setTitle("CarryBox 标记已同步")
            .setView(container)
            .setCancelable(false)
            .setPositiveButton("保存") { _, _ ->
                selectedAckUpToId = ackInput.text.toString().trim()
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
