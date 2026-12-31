package com.alan.carrybox.monitor

import com.google.gson.Gson
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Low-level HTTP client for pushing usage record batches to a user-configured endpoint.
 *
 * Security safeguards:
 * - Validates URL scheme and header format via PushPolicy before connecting
 * - Disables automatic redirects so auth headers are never forwarded to unexpected hosts
 * - Never logs auth tokens or raw credentials
 */
object UsagePushClient {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private val gson = Gson()

    data class HttpPushResponse(
        val success: Boolean,
        val statusCode: Int?,
        val message: String
    )

    fun postBatch(
        config: PushConfig,
        token: String?,
        payload: UsagePushPayload
    ): HttpPushResponse {
        val safeConfig = config.sanitized()
        val validation = PushPolicy.validatePushConfig(safeConfig, token)
        if (!validation.valid) {
            return HttpPushResponse(
                success = false,
                statusCode = null,
                message = validation.errorMessage ?: "推送配置无效"
            )
        }

        val jsonBody = if (AppRecordBatchAdapter.isAppRecordBatchEndpoint(safeConfig.endpointUrl)) {
            val batchItems = AppRecordBatchAdapter.buildBatch(
                payload,
                android.os.Build.MODEL.orEmpty()
            ) { s, e ->
                InteractionTracker.estimateActionSeconds(s, e)
            }
            gson.toJson(batchItems).toByteArray(Charsets.UTF_8)
        } else {
            gson.toJson(payload).toByteArray(Charsets.UTF_8)
        }
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(safeConfig.endpointUrl)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                doInput = true
                useCaches = false
                instanceFollowRedirects = false
                setFixedLengthStreamingMode(jsonBody.size)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "CarryBox-Android/1.0")

                val authHeaderValue = PushPolicy.buildAuthHeaderValue(safeConfig.authHeaderPrefix, token)
                if (authHeaderValue != null) {
                    val headerName = safeConfig.authHeaderName.ifBlank { PushConfig.DEFAULT_AUTH_HEADER_NAME }
                    setRequestProperty(headerName, authHeaderValue)
                }
            }

            BufferedOutputStream(connection.outputStream).use { out ->
                out.write(jsonBody)
                out.flush()
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299 && statusCode != 203) connection.inputStream else connection.errorStream
            try {
                stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    // Drain small snippet safely without retaining large responses
                    val buf = CharArray(256)
                    reader.read(buf)
                }
            } catch (_: Exception) {
                // Ignore body read failures after status code is captured
            }

            if (statusCode in 200..299 && statusCode != 203) {
                HttpPushResponse(
                    success = true,
                    statusCode = statusCode,
                    message = "HTTP $statusCode"
                )
            } else {
                HttpPushResponse(
                    success = false,
                    statusCode = statusCode,
                    message = "服务器返回 HTTP $statusCode"
                )
            }
        } catch (e: IOException) {
            HttpPushResponse(
                success = false,
                statusCode = null,
                message = PushPolicy.sanitizeErrorMessage("网络异常: ${e.javaClass.simpleName}")
            )
        } catch (e: Exception) {
            HttpPushResponse(
                success = false,
                statusCode = null,
                message = PushPolicy.sanitizeErrorMessage("推送异常: ${e.javaClass.simpleName}")
            )
        } finally {
            connection?.disconnect()
        }
    }
}
