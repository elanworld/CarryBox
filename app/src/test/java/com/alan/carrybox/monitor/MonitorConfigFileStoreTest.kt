package com.alan.carrybox.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

class MonitorConfigFileStoreTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun atomicSave_andHotReloadOnExternalFileEdit() {
        val configFile = File(tempFolder.root, "CarryBox/config.json")
        val engine = MonitorConfigFileEngine(fileProvider = { configFile })

        val initial = CarryBoxConfigDocument(
            schemaVersion = 1,
            monitor = MonitorConfig(
                monitoringEnabled = true,
                throttleMs = 1200L,
                dedupeWindowMs = 8000L,
                maxRecords = 3000,
                retentionDays = 10,
                filterEmptyTitle = false
            ),
            push = PushConfigDocument(
                enabled = true,
                endpointUrl = "https://api.example.com/carrybox/usage",
                authHeaderName = "X-Api-Key",
                authHeaderPrefix = "",
                authToken = "inline-secret-1",
                authTokenFile = "",
                intervalSeconds = 120,
                batchSize = 40,
                allowInsecureHttp = false
            ),
            previewLimit = 20
        )

        assertTrue(engine.save(initial))
        assertTrue(configFile.exists())
        // Atomic write must leave no .tmp file behind
        val tmpFile = File(configFile.parentFile, "config.json.tmp")
        assertFalse(tmpFile.exists())

        val reloaded = engine.load()
        assertEquals(initial, reloaded)

        // Simulate external AI/ADB edit to config.json with an updated mtime
        val externalJson = """
            {
              "schemaVersion": 1,
              "monitor": {
                "monitoringEnabled": false,
                "throttleMs": 2500,
                "dedupeWindowMs": 15000,
                "maxRecords": 5000,
                "retentionDays": 7,
                "filterEmptyTitle": true
              },
              "push": {
                "enabled": true,
                "endpointUrl": "https://api.example.com/v2/ingest",
                "authHeaderName": "Authorization",
                "authHeaderPrefix": "Bearer ",
                "authToken": "external-token-2",
                "authTokenFile": "",
                "intervalSeconds": 600,
                "batchSize": 80,
                "allowInsecureHttp": false
              },
              "previewLimit": 50
            }
        """.trimIndent()
        val prevMtime = configFile.lastModified()
        configFile.writeText(externalJson, StandardCharsets.UTF_8)
        configFile.setLastModified(prevMtime + 5_000L)

        // Hot reload detects mtime/size change without needing invalidateCache()
        val hotLoaded = engine.load()
        assertFalse(hotLoaded.monitor.monitoringEnabled)
        assertEquals(2500L, hotLoaded.monitor.throttleMs)
        assertEquals("https://api.example.com/v2/ingest", hotLoaded.push.endpointUrl)
        assertEquals("external-token-2", hotLoaded.push.authToken)
        assertEquals(600, hotLoaded.push.intervalSeconds)
        assertEquals(80, hotLoaded.push.batchSize)
        assertEquals(50, hotLoaded.previewLimit)
    }

    @Test
    fun injectMergeAndReplace_andFileImportWithShortcutOverrides() {
        val configFile = File(tempFolder.root, "config.json")
        val engine = MonitorConfigFileEngine(fileProvider = { configFile })

        // 1. Seed initial config
        val seed = CarryBoxConfigDocument(
            monitor = MonitorConfig(
                monitoringEnabled = true,
                throttleMs = 2000L,
                maxRecords = 4000
            ),
            push = PushConfigDocument(
                enabled = false,
                endpointUrl = "https://old.example.com/push",
                authToken = "old-token",
                intervalSeconds = 900,
                batchSize = 50
            ),
            previewLimit = 15
        )
        assertTrue(engine.save(seed))

        // 2. Partial merge: only update push.enabled, push.endpointUrl and previewLimit
        val mergeResult = engine.inject(
            configJson = """{"push":{"enabled":true,"endpointUrl":"https://new.example.com/push"},"previewLimit":25}""",
            mode = ConfigInjectMode.MERGE
        )
        assertTrue(mergeResult.success)
        val afterMerge = engine.load(forceDiskRead = true)
        // Untouched fields preserved
        assertTrue(afterMerge.monitor.monitoringEnabled)
        assertEquals(2000L, afterMerge.monitor.throttleMs)
        assertEquals(4000, afterMerge.monitor.maxRecords)
        assertEquals("old-token", afterMerge.push.authToken)
        assertEquals(900, afterMerge.push.intervalSeconds)
        // Updated fields applied
        assertTrue(afterMerge.push.enabled)
        assertEquals("https://new.example.com/push", afterMerge.push.endpointUrl)
        assertEquals(25, afterMerge.previewLimit)

        // 3. Full replace from external file + shortcut override on top
        val importFile = File(tempFolder.root, "incoming.json")
        importFile.writeText(
            """
            {
              "monitor": {
                "monitoringEnabled": false,
                "throttleMs": 1000
              },
              "push": {
                "enabled": true,
                "endpointUrl": "http://192.168.1.50:8080/usage",
                "allowInsecureHttp": true,
                "batchSize": 30
              }
            }
            """.trimIndent(),
            StandardCharsets.UTF_8
        )

        val replaceResult = engine.inject(
            configFilePath = importFile.absolutePath,
            mode = ConfigInjectMode.REPLACE,
            overrideAuthToken = "shortcut-token",
            overrideMonitoringEnabled = true
        )
        assertTrue(replaceResult.success)

        val afterReplace = engine.load(forceDiskRead = true)
        // Replace reset previewLimit and maxRecords to defaults
        assertEquals(CarryBoxConfigDocument.DEFAULT_PREVIEW_LIMIT, afterReplace.previewLimit)
        assertEquals(MonitorConfig.DEFAULT_MAX_RECORDS, afterReplace.monitor.maxRecords)
        // File values + shortcut overrides applied
        assertTrue(afterReplace.monitor.monitoringEnabled)
        assertEquals(1000L, afterReplace.monitor.throttleMs)
        assertTrue(afterReplace.push.enabled)
        assertEquals("http://192.168.1.50:8080/usage", afterReplace.push.endpointUrl)
        assertTrue(afterReplace.push.allowInsecureHttp)
        assertEquals(30, afterReplace.push.batchSize)
        assertEquals("shortcut-token", afterReplace.push.authToken)
    }

    @Test
    fun authTokenFilePriority_trimming_andFallbackToInlineToken() {
        val configFile = File(tempFolder.root, "config.json")
        val tokenFile = File(tempFolder.root, "token.txt")
        tokenFile.writeText("  fresh-jwt-token-xyz\n\r\t ", StandardCharsets.UTF_8)

        val engine = MonitorConfigFileEngine(fileProvider = { configFile })
        val doc = CarryBoxConfigDocument(
            push = PushConfigDocument(
                enabled = true,
                endpointUrl = "https://api.example.com/events",
                authToken = "inline-fallback-token",
                authTokenFile = tokenFile.absolutePath
            )
        )
        assertTrue(engine.save(doc))

        // Token file takes priority and trims whitespace/newlines
        assertEquals("fresh-jwt-token-xyz", engine.resolveEffectivePushToken())

        // External refresh of token file takes effect immediately without touching config.json
        tokenFile.writeText("rotated-token-999\n", StandardCharsets.UTF_8)
        assertEquals("rotated-token-999", engine.resolveEffectivePushToken())

        // Blank token file falls back to inline authToken
        tokenFile.writeText("   \n  ", StandardCharsets.UTF_8)
        assertEquals("inline-fallback-token", engine.resolveEffectivePushToken())

        // Missing token file also falls back gracefully to inline authToken
        assertTrue(tokenFile.delete())
        assertEquals("inline-fallback-token", engine.resolveEffectivePushToken())

        // When inline token is also empty, returns null without crashing
        engine.update { it.copy(push = it.push.copy(authToken = "")) }
        assertNull(engine.resolveEffectivePushToken())
    }

    @Test
    fun corruptJsonAndInvalidInjection_fallBackSafelyWithoutCrashing() {
        val configFile = File(tempFolder.root, "config.json")
        configFile.writeText("{not valid json!!!", StandardCharsets.UTF_8)

        val engine = MonitorConfigFileEngine(fileProvider = { configFile })
        val loadedCorrupt = engine.load()
        assertEquals(CarryBoxConfigDocument().sanitized(), loadedCorrupt)

        // Malformed field types & out-of-range values are sanitized safely
        val prevMtime = configFile.lastModified()
        configFile.writeText(
            """
            {
              "monitor": {
                "monitoringEnabled": "true",
                "throttleMs": 10,
                "maxRecords": "not-a-number",
                "retentionDays": 9999
              },
              "push": {
                "intervalSeconds": 1,
                "batchSize": 50000
              },
              "previewLimit": -5
            }
            """.trimIndent(),
            StandardCharsets.UTF_8
        )
        configFile.setLastModified(prevMtime + 5_000L)

        val sanitized = engine.load()
        assertTrue(sanitized.monitor.monitoringEnabled)
        assertEquals(MonitorConfig.MIN_THROTTLE_MS, sanitized.monitor.throttleMs)
        assertEquals(MonitorConfig.DEFAULT_MAX_RECORDS, sanitized.monitor.maxRecords)
        assertEquals(MonitorConfig.MAX_RETENTION_DAYS, sanitized.monitor.retentionDays)
        assertEquals(PushConfig.MIN_INTERVAL_SECONDS, sanitized.push.intervalSeconds)
        assertEquals(PushConfig.MAX_BATCH_SIZE, sanitized.push.batchSize)
        assertEquals(1, sanitized.previewLimit)

        // Save valid config then verify invalid JSON or invalid push URL injection does NOT overwrite it
        val good = CarryBoxConfigDocument(
            monitor = MonitorConfig(monitoringEnabled = true),
            push = PushConfigDocument(enabled = false, endpointUrl = "https://safe.example.com/ingest")
        )
        assertTrue(engine.save(good))

        val badJsonResult = engine.inject(configJson = "{broken")
        assertFalse(badJsonResult.success)

        // Enabling push with HTTP when allowInsecureHttp=false must fail validation and keep old file intact
        val badPushResult = engine.inject(
            overridePushEnabled = true,
            overrideEndpointUrl = "http://insecure.example.com/push",
            overrideAllowInsecureHttp = false
        )
        assertFalse(badPushResult.success)

        val stillGood = engine.load(forceDiskRead = true)
        assertEquals(good.sanitized(), stillGood)
    }

    @Test
    fun legacySharedPreferencesAutoMigration_exportsOnceWhenConfigMissing() {
        val configFile = File(tempFolder.root, "CarryBox/config.json")
        assertFalse(configFile.exists())

        val legacyDoc = CarryBoxConfigDocument(
            monitor = MonitorConfig(
                monitoringEnabled = true,
                throttleMs = 3000L,
                retentionDays = 21
            ),
            push = PushConfigDocument(
                enabled = true,
                endpointUrl = "https://legacy.example.com/sync",
                authToken = "legacy-token-123",
                intervalSeconds = 450,
                batchSize = 60
            ),
            previewLimit = 20
        )

        var legacyReadCount = 0
        val engine = MonitorConfigFileEngine(
            fileProvider = { configFile },
            legacyReader = {
                legacyReadCount++
                legacyDoc
            }
        )

        // First load triggers migration and exports config.json
        val firstLoad = engine.load()
        assertEquals(legacyDoc.sanitized(), firstLoad)
        assertTrue(configFile.exists())
        assertEquals(1, legacyReadCount)

        // Subsequent load reads from config.json directly and does not re-migrate
        val secondEngine = MonitorConfigFileEngine(
            fileProvider = { configFile },
            legacyReader = {
                legacyReadCount++
                CarryBoxConfigDocument(monitor = MonitorConfig(monitoringEnabled = false))
            }
        )
        val secondLoad = secondEngine.load()
        assertEquals(legacyDoc.sanitized(), secondLoad)
        assertEquals(1, legacyReadCount)
        assertNotNull(secondLoad.push.endpointUrl)
    }
}
