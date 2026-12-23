package com.alan.carrybox.monitor

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Extracts only a coarse, privacy-safe window/page title from an AccessibilityEvent and
 * optionally a shallow inspection of top-level toolbar/title nodes.
 *
 * Strictly NEVER scrapes EditText/password fields, WebViews, or scrollable message lists.
 */
object SafeWindowTitleExtractor {

    private const val MAX_TRAVERSAL_DEPTH = 4
    private const val MAX_NODES_VISITED = 24

    /**
     * Resolves a human-readable application label for [packageName], falling back safely
     * to [packageName] if lookup is unavailable.
     */
    fun resolveAppName(context: Context, packageName: String): String {
        return try {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            val label = pm.getApplicationLabel(appInfo)?.toString()?.trim()
            if (!label.isNullOrEmpty()) label else packageName
        } catch (_: Exception) {
            packageName
        }
    }

    /**
     * Extracts a single sanitized coarse page/window title. Returns empty string if no safe
     * coarse title is available or if the package suppresses titles.
     */
    fun extractCoarseTitle(
        event: AccessibilityEvent,
        rootNode: AccessibilityNodeInfo?,
        packageName: String
    ): String {
        if (TitleSanitizer.shouldSuppressTitleForPackage(packageName)) {
            return ""
        }

        // 1. Prefer AccessibilityEvent's window state title (event.text / event.contentDescription)
        val candidates = ArrayList<String?>(4)
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (!event.text.isNullOrEmpty()) {
                for (cs in event.text) {
                    candidates.add(cs?.toString())
                }
            }
            if (!event.contentDescription.isNullOrBlank()) {
                candidates.add(event.contentDescription.toString())
            }
        }

        val eventTitle = TitleSanitizer.pickFirstSafeTitle(candidates, packageName)
        if (eventTitle.isNotEmpty()) {
            return eventTitle
        }

        // 2. Fallback: shallow inspection of top-level toolbar/title TextView nodes only
        if (rootNode == null) return ""
        val visited = intArrayOf(0)
        val nodeCandidate = findToolbarTitle(rootNode, 0, visited, packageName)
        return TitleSanitizer.sanitizeTitle(nodeCandidate, packageName)
    }

    private fun findToolbarTitle(
        node: AccessibilityNodeInfo,
        depth: Int,
        visited: IntArray,
        packageName: String
    ): String? {
        if (depth > MAX_TRAVERSAL_DEPTH || visited[0] >= MAX_NODES_VISITED) return null
        visited[0]++

        // Never inspect password fields, editable inputs, WebViews, or scrollable message lists
        if (node.isPassword || node.isEditable) return null
        val className = node.className?.toString()
        if (TitleSanitizer.isDisallowedNodeClass(className)) return null

        val viewId = node.viewIdResourceName
        val nodeText = node.text?.toString()
        if (!nodeText.isNullOrBlank() && TitleSanitizer.isLikelyTitleResourceId(viewId)) {
            val safe = TitleSanitizer.sanitizeTitle(nodeText, packageName)
            if (safe.isNotEmpty()) return safe
        }

        val childCount = node.childCount.coerceAtMost(8)
        for (i in 0 until childCount) {
            if (visited[0] >= MAX_NODES_VISITED) break
            val child = node.getChild(i) ?: continue
            try {
                val found = findToolbarTitle(child, depth + 1, visited, packageName)
                if (!found.isNullOrEmpty()) return found
            } finally {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    child.recycle()
                }
            }
        }
        return null
    }
}
