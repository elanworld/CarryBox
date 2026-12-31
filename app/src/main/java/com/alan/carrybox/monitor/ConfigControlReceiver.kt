package com.alan.carrybox.monitor

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.gson.Gson
import java.util.concurrent.Executors

/**
 * Exported BroadcastReceiver enabling zero-UI configuration injection and hot reload
 * from ADB (`am broadcast`), Termux/SSH automation, or Tasker Send Intent.
 *
 * Supported actions:
 * - com.alan.carrybox.action.INJECT_CONFIG
 * - com.alan.carrybox.action.RELOAD_CONFIG
 */
class ConfigControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_INJECT_CONFIG && action != ACTION_RELOAD_CONFIG) return

        val appContext = context.applicationContext
        val ordered = isOrderedBroadcast
        val pendingResult = goAsync()

        workerExecutor.execute {
            try {
                when (action) {
                    ACTION_INJECT_CONFIG -> handleInjectConfig(appContext, intent, ordered, pendingResult)
                    ACTION_RELOAD_CONFIG -> handleReloadConfig(appContext, ordered, pendingResult)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Config control broadcast failed: ${e.javaClass.simpleName}")
                if (ordered) {
                    val payload = gson.toJson(
                        mapOf(
                            "ok" to false,
                            "message" to "处理配置广播失败: ${e.javaClass.simpleName}"
                        )
                    )
                    pendingResult.setResult(RESULT_ERROR, payload, null)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun handleInjectConfig(
        appContext: Context,
        intent: Intent,
        ordered: Boolean,
        pendingResult: PendingResult
    ) {
        val configJson = intent.getStringExtra(EXTRA_CONFIG_JSON)
        val configFile = intent.getStringExtra(EXTRA_CONFIG_FILE)
        val mode = ConfigInjectMode.parse(intent.getStringExtra(EXTRA_MODE))

        val overrideAuthToken = if (intent.hasExtra(EXTRA_AUTH_TOKEN)) {
            intent.getStringExtra(EXTRA_AUTH_TOKEN) ?: ""
        } else {
            null
        }
        val overrideAuthTokenFile = if (intent.hasExtra(EXTRA_AUTH_TOKEN_FILE)) {
            intent.getStringExtra(EXTRA_AUTH_TOKEN_FILE) ?: ""
        } else {
            null
        }
        val overrideEndpointUrl = if (intent.hasExtra(EXTRA_ENDPOINT_URL)) {
            intent.getStringExtra(EXTRA_ENDPOINT_URL) ?: ""
        } else {
            null
        }
        val overridePushEnabled = extractBooleanExtra(intent, EXTRA_PUSH_ENABLED)
        val overrideMonitoringEnabled = extractBooleanExtra(intent, EXTRA_MONITORING_ENABLED)
        val overrideAllowInsecureHttp = extractBooleanExtra(intent, EXTRA_ALLOW_INSECURE_HTTP)

        val result = MonitorConfigStore.injectConfig(
            context = appContext,
            configJson = configJson,
            configFilePath = configFile,
            mode = mode,
            overrideAuthToken = overrideAuthToken,
            overrideAuthTokenFile = overrideAuthTokenFile,
            overrideEndpointUrl = overrideEndpointUrl,
            overridePushEnabled = overridePushEnabled,
            overrideMonitoringEnabled = overrideMonitoringEnabled,
            overrideAllowInsecureHttp = overrideAllowInsecureHttp
        )

        if (result.success) {
            try {
                UsageRepository.getInstance(appContext)
                    .clearCursorFailures(UsageDatabaseHelper.CURSOR_SERVER_PUSH)
            } catch (_: Exception) {
                // Non-fatal
            }
            UsagePushManager.syncSchedule(appContext)
        }

        // Log only non-secret status metadata (never log authToken)
        Log.i(TAG, "INJECT_CONFIG ok=${result.success} path=${result.configPath}")

        if (ordered) {
            val response = linkedMapOf<String, Any>(
                "ok" to result.success,
                "message" to result.message,
                "configPath" to result.configPath
            )
            result.document?.let { doc ->
                response["monitoringEnabled"] = doc.monitor.monitoringEnabled
                response["pushEnabled"] = doc.push.enabled
                response["hasPushToken"] = MonitorConfigStore.hasPushToken(appContext)
            }
            pendingResult.setResult(
                if (result.success) Activity.RESULT_OK else RESULT_ERROR,
                gson.toJson(response),
                null
            )
        }
    }

    private fun handleReloadConfig(
        appContext: Context,
        ordered: Boolean,
        pendingResult: PendingResult
    ) {
        val doc = MonitorConfigStore.reloadFromDisk(appContext)
        UsagePushManager.syncSchedule(appContext)
        val activePath = MonitorConfigStore.getActiveConfigFilePath(appContext)

        Log.i(
            TAG,
            "RELOAD_CONFIG path=$activePath monitoring=${doc.monitor.monitoringEnabled} push=${doc.push.enabled}"
        )

        if (ordered) {
            val response = linkedMapOf<String, Any>(
                "ok" to true,
                "message" to "已重新加载本地配置并刷新推送调度",
                "configPath" to activePath,
                "monitoringEnabled" to doc.monitor.monitoringEnabled,
                "pushEnabled" to doc.push.enabled,
                "hasPushToken" to MonitorConfigStore.hasPushToken(appContext)
            )
            pendingResult.setResult(Activity.RESULT_OK, gson.toJson(response), null)
        }
    }

    @Suppress("DEPRECATION")
    private fun extractBooleanExtra(intent: Intent, key: String): Boolean? {
        val extras = intent.extras ?: return null
        if (!extras.containsKey(key)) return null
        val raw = extras.get(key) ?: return null
        return when (raw) {
            is Boolean -> raw
            is String -> MonitorConfigFileEngine.parseBooleanFlexible(raw)
            is Number -> raw.toInt() != 0
            else -> null
        }
    }

    companion object {
        private const val TAG = "CarryBoxConfigCtrl"
        private const val RESULT_ERROR = 1

        const val ACTION_INJECT_CONFIG = "com.alan.carrybox.action.INJECT_CONFIG"
        const val ACTION_RELOAD_CONFIG = "com.alan.carrybox.action.RELOAD_CONFIG"

        const val EXTRA_CONFIG_JSON = "config_json"
        const val EXTRA_CONFIG_FILE = "config_file"
        const val EXTRA_MODE = "mode"
        const val EXTRA_AUTH_TOKEN = "auth_token"
        const val EXTRA_AUTH_TOKEN_FILE = "auth_token_file"
        const val EXTRA_ENDPOINT_URL = "endpoint_url"
        const val EXTRA_PUSH_ENABLED = "push_enabled"
        const val EXTRA_MONITORING_ENABLED = "monitoring_enabled"
        const val EXTRA_ALLOW_INSECURE_HTTP = "allow_insecure_http"

        private val gson = Gson()
        private val workerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "carrybox-config-ctrl").apply { isDaemon = true }
        }
    }
}
