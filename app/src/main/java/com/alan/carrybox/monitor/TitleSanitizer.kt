package com.alan.carrybox.monitor

import java.util.Locale

/**
 * Privacy-preserving filter and sanitizer for foreground package names and coarse window titles.
 *
 * Strictly avoids collecting passwords, OTPs, user input fields, message bodies, or sensitive PII.
 */
object TitleSanitizer {

    const val MAX_TITLE_LENGTH = 64

    /**
     * System overlays, input methods, lock screens, and password managers that should not be
     * recorded as foreground usage or whose titles must be omitted.
     */
    private val IGNORED_PACKAGES = setOf(
        "com.android.systemui",
        "android",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.google.android.inputmethod.latin",
        "com.sohu.inputmethod.sogou",
        "com.baidu.input",
        "com.iflytek.inputmethod",
        "com.tencent.wetype",
        "com.samsung.android.honeyboard",
        "com.touchtype.swiftkey"
    )

    private val IGNORED_WINDOW_CLASS_KEYWORDS = listOf(
        "toast",
        "popupwindow",
        "volumedialog",
        "statusbar",
        "navigationbar",
        "notificationshade",
        "keyguard",
        "inputmethod",
        "softinputwindow",
        "chooseractivity",
        "resolveractivity"
    )

    private val IGNORED_PACKAGE_KEYWORDS = listOf(
        "inputmethod",
        ".ime",
        "keyboard",
        "keyguard",
        "lockscreen"
    )

    /**
     * Packages where we may still know the app opened, or skip title extraction completely
     * to prevent leaking sensitive titles (password managers, authenticators, permission dialogs).
     */
    private val TITLE_SUPPRESSED_PACKAGE_KEYWORDS = listOf(
        "keepass",
        "bitwarden",
        "1password",
        "onepassword",
        "lastpass",
        "dashlane",
        "authenticator",
        "totp",
        "authy",
        "permissioncontroller",
        "packageinstaller",
        "credential",
        "autofill",
        "biometric",
        "keychain"
    )

    private val DISALLOWED_VIEW_CLASS_KEYWORDS = listOf(
        "edittext",
        "autocompletetextview",
        "password",
        "webview",
        "recyclerview",
        "listview",
        "scrollview",
        "gridview"
    )

    private val SENSITIVE_TITLE_KEYWORDS = listOf(
        "password",
        "passcode",
        "passwd",
        "pwd",
        "secret",
        "token",
        "api key",
        "apikey",
        "private key",
        "verification code",
        "otp",
        "cvv",
        "pin code",
        "密码",
        "口令",
        "验证码",
        "校验码",
        "动态码",
        "身份证",
        "银行卡",
        "支付密码",
        "私钥",
        "助记词"
    )

    private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val LONG_DIGIT_RUN_REGEX = Regex("\\d{6,}")
    private val STANDALONE_OTP_REGEX = Regex("(?<!\\d)\\d{4,6}(?!\\d)")
    private val URL_QUERY_REGEX = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CONTROL_CHAR_REGEX = Regex("[\\p{Cntrl}&&[^\r\n\t]]")

    /**
     * Returns true if the package is an IME/system overlay/system dialog that should be skipped.
     */
    fun shouldIgnorePackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return true
        val lower = packageName.trim().lowercase(Locale.US)
        if (lower in IGNORED_PACKAGES) return true
        return IGNORED_PACKAGE_KEYWORDS.any { lower.contains(it) }
    }

    /**
     * Returns true if the event window class represents an unrelated system popup/toast/overlay.
     */
    fun isIgnoredWindowClass(className: String?): Boolean {
        if (className.isNullOrBlank()) return false
        val lower = className.trim().lowercase(Locale.US)
        return IGNORED_WINDOW_CLASS_KEYWORDS.any { lower.contains(it) }
    }

    /**
     * Returns true if titles should never be extracted for this package (e.g., password managers).
     */
    fun shouldSuppressTitleForPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return true
        val lower = packageName.trim().lowercase(Locale.US)
        return TITLE_SUPPRESSED_PACKAGE_KEYWORDS.any { lower.contains(it) }
    }

    /**
     * Returns true if a node class name represents an editable input, password view, web body,
     * or scrollable message list that must never be scraped.
     */
    fun isDisallowedNodeClass(className: String?): Boolean {
        if (className.isNullOrBlank()) return false
        val lower = className.lowercase(Locale.US)
        return DISALLOWED_VIEW_CLASS_KEYWORDS.any { lower.contains(it) }
    }

    /**
     * Returns true if the view resource ID looks like a toolbar/header/title element.
     */
    fun isLikelyTitleResourceId(viewIdResourceName: String?): Boolean {
        if (viewIdResourceName.isNullOrBlank()) return false
        val lower = viewIdResourceName.lowercase(Locale.US)
        return lower.contains("title") ||
            lower.contains("toolbar") ||
            lower.contains("header") ||
            lower.contains("action_bar") ||
            lower.contains("topbar") ||
            lower.contains("nav_bar")
    }

    /**
     * Sanitizes a candidate coarse window/page title. Returns empty string if the text looks
     * sensitive, resembles user input/message body, or has no safe coarse title content.
     */
    fun sanitizeTitle(rawCandidate: String?, packageName: String? = null): String {
        if (rawCandidate.isNullOrBlank()) return ""
        if (packageName != null && shouldSuppressTitleForPackage(packageName)) return ""

        // Reject multi-line text blocks (typical of chat messages or article bodies)
        val trimmedRaw = rawCandidate.trim()
        if (trimmedRaw.contains('\n') || trimmedRaw.contains('\r')) {
            return ""
        }

        val cleaned = trimmedRaw
            .replace(CONTROL_CHAR_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

        if (cleaned.isEmpty()) return ""

        // Reject bracket-wrapped empty collections like "[]"
        if (cleaned == "[]" || cleaned == "null") return ""

        // Reject overly long sentences that look like message content rather than a page title
        if (cleaned.length > 96) return ""

        val lower = cleaned.lowercase(Locale.US)

        // Reject if any sensitive keyword appears
        if (SENSITIVE_TITLE_KEYWORDS.any { lower.contains(it) }) return ""

        // Reject emails, URLs with query strings, long digit sequences (phone/card/ID/OTP)
        if (EMAIL_REGEX.containsMatchIn(cleaned)) return ""
        if (URL_QUERY_REGEX.containsMatchIn(cleaned)) return ""
        if (LONG_DIGIT_RUN_REGEX.containsMatchIn(cleaned)) return ""

        // Reject standalone 4-6 digit codes if string is short or contains "code"/"码"
        if (STANDALONE_OTP_REGEX.containsMatchIn(cleaned) &&
            (cleaned.length <= 16 || lower.contains("code") || cleaned.contains("码"))
        ) {
            return ""
        }

        // Reject strings masked like password bullets
        if (cleaned.all { it == '*' || it == '•' || it == '●' || it == ' ' }) return ""

        return if (cleaned.length > MAX_TITLE_LENGTH) {
            cleaned.substring(0, MAX_TITLE_LENGTH).trim()
        } else {
            cleaned
        }
    }

    /**
     * Picks the first safe candidate from an ordered list of title candidates.
     */
    fun pickFirstSafeTitle(candidates: List<String?>, packageName: String? = null): String {
        if (packageName != null && shouldSuppressTitleForPackage(packageName)) return ""
        for (candidate in candidates) {
            val safe = sanitizeTitle(candidate, packageName)
            if (safe.isNotEmpty()) return safe
        }
        return ""
    }
}
