package com.alan.carrybox

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.alan.carrybox.monitor.CarryBoxConfigDocument
import com.alan.carrybox.monitor.ConfigInjectMode
import com.alan.carrybox.monitor.MonitorConfigFileEngine
import com.alan.carrybox.monitor.MonitorConfigStore
import com.alan.carrybox.monitor.UsageDatabaseHelper
import com.alan.carrybox.monitor.UsagePushManager
import com.alan.carrybox.monitor.UsageRepository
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
 * Tasker plugin action for injecting / merging / replacing CarryBox local config.json
 * and hot-reloading monitoring & active server push schedules without opening UI.
 */
@TaskerInputRoot
class InjectConfigTaskerInput @JvmOverloads constructor(
    @field:TaskerInputField("configJson", labelResIdName = "tasker_in_config_json")
    var configJson: String? = "",
    @field:TaskerInputField("configFilePath", labelResIdName = "tasker_in_config_file_path")
    var configFilePath: String? = "",
    @field:TaskerInputField("mode", labelResIdName = "tasker_in_config_mode")
    var mode: String? = "merge"
)

@TaskerOutputObject
class InjectConfigTaskerOutput(
    @get:TaskerOutputVariable(
        "cb_config_status",
        labelResIdName = "tasker_out_cb_config_status",
        htmlLabelResIdName = "tasker_out_cb_config_status_html"
    )
    var configStatus: String?,
    @get:TaskerOutputVariable(
        "cb_config_path",
        labelResIdName = "tasker_out_cb_config_path",
        htmlLabelResIdName = "tasker_out_cb_config_path_html"
    )
    var configPath: String?,
    @get:TaskerOutputVariable(
        "cb_config_json",
        labelResIdName = "tasker_out_cb_config_json",
        htmlLabelResIdName = "tasker_out_cb_config_json_html"
    )
    var configJson: String?
)

class InjectConfigTaskerHelper(config: TaskerPluginConfig<InjectConfigTaskerInput>) :
    TaskerPluginConfigHelper<InjectConfigTaskerInput, InjectConfigTaskerOutput, InjectConfigTaskerRunner>(config) {

    override val inputClass: Class<InjectConfigTaskerInput> = InjectConfigTaskerInput::class.java
    override val outputClass: Class<InjectConfigTaskerOutput> = InjectConfigTaskerOutput::class.java
    override val runnerClass: Class<InjectConfigTaskerRunner> = InjectConfigTaskerRunner::class.java

    override fun addToStringBlurb(
        input: TaskerInput<InjectConfigTaskerInput>,
        blurbBuilder: StringBuilder
    ) {
        val mode = ConfigInjectMode.parse(input.regular.mode).name.lowercase()
        val filePath = input.regular.configFilePath?.trim().orEmpty()
        val jsonLen = input.regular.configJson?.trim()?.length ?: 0
        blurbBuilder.append("mode: ").append(mode)
        if (filePath.isNotEmpty()) {
            blurbBuilder.append(", file: ").append(filePath)
        }
        if (jsonLen > 0) {
            blurbBuilder.append(", json: ").append(jsonLen).append(" chars")
        }
    }
}

class InjectConfigTaskerRunner :
    TaskerPluginRunnerAction<InjectConfigTaskerInput, InjectConfigTaskerOutput>() {

    override fun run(
        context: Context,
        input: TaskerInput<InjectConfigTaskerInput>
    ): TaskerPluginResult<InjectConfigTaskerOutput> {
        return try {
            val appContext = context.applicationContext
            val mode = ConfigInjectMode.parse(input.regular.mode)
            val result = MonitorConfigStore.injectConfig(
                context = appContext,
                configJson = input.regular.configJson,
                configFilePath = input.regular.configFilePath,
                mode = mode
            )

            if (!result.success) {
                return TaskerPluginResultErrorWithOutput(400, result.message)
            }

            try {
                UsageRepository.getInstance(appContext)
                    .clearCursorFailures(UsageDatabaseHelper.CURSOR_SERVER_PUSH)
            } catch (_: Exception) {
                // Non-fatal: config write already succeeded
            }
            UsagePushManager.syncSchedule(appContext)

            val safeDocForOutput = redactSensitiveFields(
                result.document ?: MonitorConfigStore.loadConfigDocument(appContext)
            )
            val output = InjectConfigTaskerOutput(
                configStatus = result.message,
                configPath = result.configPath,
                configJson = MonitorConfigFileEngine.toPrettyJson(safeDocForOutput)
            )
            TaskerPluginResultSucess(output)
        } catch (e: Exception) {
            TaskerPluginResultErrorWithOutput(
                500,
                "注入 CarryBox 配置失败: ${e.javaClass.simpleName}"
            )
        }
    }

    private fun redactSensitiveFields(document: CarryBoxConfigDocument): CarryBoxConfigDocument {
        val maskedToken = if (document.push.authToken.isNotEmpty()) "***" else ""
        return document.copy(
            push = document.push.copy(authToken = maskedToken)
        )
    }
}

class ActivityConfigInjectConfigTaskerAction :
    Activity(), TaskerPluginConfig<InjectConfigTaskerInput> {

    override val context: Context
        get() = applicationContext

    private val taskerHelper by lazy { InjectConfigTaskerHelper(this) }

    private var selectedMode: String = "merge"
    private var selectedConfigJson: String = ""
    private var selectedConfigFilePath: String = ""

    private val modeOptions = listOf("merge", "replace")

    override val inputForTasker: TaskerInput<InjectConfigTaskerInput>
        get() = TaskerInput(
            InjectConfigTaskerInput(
                configJson = selectedConfigJson,
                configFilePath = selectedConfigFilePath,
                mode = selectedMode
            )
        )

    override fun assignFromInput(input: TaskerInput<InjectConfigTaskerInput>) {
        selectedMode = if (ConfigInjectMode.parse(input.regular.mode) == ConfigInjectMode.REPLACE) {
            "replace"
        } else {
            "merge"
        }
        selectedConfigJson = input.regular.configJson?.trim().orEmpty()
        selectedConfigFilePath = input.regular.configFilePath?.trim().orEmpty()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        taskerHelper.onCreate()
        showConfigDialog()
    }

    private fun showConfigDialog() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val gap = (8 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val tipText = TextView(this).apply {
            text = "支持局部合并 (merge) 或全量覆盖 (replace)，写入本地 config.json 后立即热重载推送调度。当前配置路径：${MonitorConfigStore.getActiveConfigFilePath(this@ActivityConfigInjectConfigTaskerAction)}"
            textSize = 12f
        }

        val modeLabel = TextView(this).apply {
            text = "注入模式 (mode)"
            setPadding(0, gap, 0, 0)
        }
        val modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@ActivityConfigInjectConfigTaskerAction,
                android.R.layout.simple_spinner_dropdown_item,
                modeOptions
            )
            setSelection(modeOptions.indexOf(selectedMode).coerceAtLeast(0))
        }

        val fileLabel = TextView(this).apply {
            text = "配置文件路径 configFilePath（可选，支持 Tasker 变量）"
            setPadding(0, gap, 0, 0)
        }
        val fileInput = EditText(this).apply {
            hint = "例如 /sdcard/CarryBox/config.json 或 %cb_cfg_file"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(selectedConfigFilePath)
        }

        val jsonLabel = TextView(this).apply {
            text = "配置 JSON 内容 configJson（可选，支持 Tasker 变量）"
            setPadding(0, gap, 0, 0)
        }
        val jsonInput = EditText(this).apply {
            hint = "{\"monitor\":{\"monitoringEnabled\":true},\"push\":{\"enabled\":true,\"endpointUrl\":\"https://...\"}}"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
            setText(selectedConfigJson)
        }

        container.addView(tipText)
        container.addView(modeLabel)
        container.addView(modeSpinner)
        container.addView(fileLabel)
        container.addView(fileInput)
        container.addView(jsonLabel)
        container.addView(jsonInput)

        val scrollView = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("CarryBox 注入配置")
            .setView(scrollView)
            .setCancelable(false)
            .setPositiveButton("保存") { _, _ ->
                selectedMode = modeOptions[modeSpinner.selectedItemPosition]
                selectedConfigFilePath = fileInput.text.toString().trim()
                selectedConfigJson = jsonInput.text.toString().trim()
                taskerHelper.finishForTasker()
            }
            .setNegativeButton("取消") { _, _ ->
                setResult(RESULT_CANCELED)
                finish()
            }
            .show()
    }
}
