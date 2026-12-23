package com.alan.carrybox

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.alan.carrybox.monitor.TaskerAuthManager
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
 * Tasker plugin action to query today's UsageStats with Tasker access key authentication.
 */

// 输入定义类
@TaskerInputRoot
class UsageTaskerInput @JvmOverloads constructor(
    @field:TaskerInputField("input", labelResIdName = "tasker_in_access_key") var input: String? = null
)

// 输出定义类
@TaskerOutputObject
class UsageTaskerOutput(
    @get:TaskerOutputVariable(
        "result",
        labelResIdName = "tasker_out_usage_result",
        htmlLabelResIdName = "tasker_out_usage_result_html"
    ) var result: String?
)

// 配置
class UsageTaskerHelper(config: TaskerPluginConfig<UsageTaskerInput>) :
    TaskerPluginConfigHelper<UsageTaskerInput, UsageTaskerOutput, UsageTaskerRunner>(config) {
    override val inputClass: Class<UsageTaskerInput> = UsageTaskerInput::class.java
    override val outputClass: Class<UsageTaskerOutput> = UsageTaskerOutput::class.java
    override val runnerClass: Class<UsageTaskerRunner> = UsageTaskerRunner::class.java
}

// 执行类
class UsageTaskerRunner : TaskerPluginRunnerAction<UsageTaskerInput, UsageTaskerOutput>() {
    @Volatile
    private var usageStatsService: UsageStatsService? = null

    // ServiceConnection to interact with UsageStatsService
    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? UsageStatsService.LocalBinder
            usageStatsService = binder?.getService()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            usageStatsService = null
        }
    }

    override fun run(
        context: Context,
        input: TaskerInput<UsageTaskerInput>
    ): TaskerPluginResult<UsageTaskerOutput> {
        if (!TaskerAuthManager.verifyRequest(context, input.regular.input)) {
            return TaskerPluginResultErrorWithOutput(
                401,
                "未授权：请在 CarryBox 启用 Tasker 鉴权查询并传入有效访问密钥"
            )
        }

        val intent = Intent(context, UsageStatsService::class.java)
        val bound = context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        if (!bound) {
            return TaskerPluginResultErrorWithOutput(500, "无法绑定 UsageStatsService")
        }

        return try {
            val maxWaitTimeMs = 5000
            val intervalMs = 100
            var waitedTime = 0

            while (usageStatsService == null && waitedTime < maxWaitTimeMs) {
                Thread.sleep(intervalMs.toLong())
                waitedTime += intervalMs
            }

            if (usageStatsService != null) {
                val appUsageList = usageStatsService?.queryTodayUsage() ?: emptyList()
                val json = Gson().toJson(appUsageList)
                TaskerPluginResultSucess(UsageTaskerOutput(json))
            } else {
                TaskerPluginResultErrorWithOutput(504, "Service binding timed out")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            TaskerPluginResultErrorWithOutput(500, "Service binding interrupted")
        } finally {
            try {
                context.unbindService(serviceConnection)
            } catch (_: Exception) {
                // Ignore if already unbound
            }
        }
    }
}

// 编辑界面类
class ActivityConfigUsageTaskerAction : Activity(), TaskerPluginConfig<UsageTaskerInput> {

    override val context: Context
        get() = applicationContext

    private val taskerHelper by lazy { UsageTaskerHelper(this) }
    private var configuredKey: String = ""

    override val inputForTasker: TaskerInput<UsageTaskerInput>
        get() = TaskerInput(UsageTaskerInput(configuredKey))

    override fun assignFromInput(input: TaskerInput<UsageTaskerInput>) {
        configuredKey = input.regular.input?.trim().orEmpty()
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
        val label = TextView(this).apply {
            text = "请输入 CarryBox Tasker 访问密钥（支持 Tasker 变量如 %CARRYBOX_KEY）"
        }
        val keyInput = EditText(this).apply {
            hint = "在 CarryBox 前台监控设置页生成"
            setText(configuredKey)
        }
        container.addView(label)
        container.addView(keyInput)

        AlertDialog.Builder(this)
            .setTitle("Query Usage 鉴权配置")
            .setView(container)
            .setCancelable(false)
            .setPositiveButton("保存") { _, _ ->
                configuredKey = keyInput.text.toString().trim()
                taskerHelper.finishForTasker()
            }
            .setNegativeButton("取消") { _, _ ->
                setResult(RESULT_CANCELED)
                finish()
            }
            .show()
    }
}
