package com.alan.carrybox.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleSanitizerTest {

    @Test
    fun sanitizeTitle_keepsNormalCoarsePageTitles() {
        assertEquals("设置", TitleSanitizer.sanitizeTitle("  设置  ", "com.android.settings"))
        assertEquals("GitHub - Explore", TitleSanitizer.sanitizeTitle("GitHub - Explore", "com.android.chrome"))
    }

    @Test
    fun sanitizeTitle_rejectsSensitiveKeywordsPasswordsOtpsAndMessages() {
        assertEquals("", TitleSanitizer.sanitizeTitle("请输入登录密码", "com.example.app"))
        assertEquals("", TitleSanitizer.sanitizeTitle("Your OTP is 482910", "com.example.app"))
        assertEquals("", TitleSanitizer.sanitizeTitle("验证码 123456", "com.example.app"))
        assertEquals("", TitleSanitizer.sanitizeTitle("user@example.com", "com.example.app"))
        assertEquals("", TitleSanitizer.sanitizeTitle("13800138000", "com.example.app"))
        assertEquals("", TitleSanitizer.sanitizeTitle("••••••", "com.example.app"))
        assertEquals("", TitleSanitizer.sanitizeTitle("Line 1\nLine 2 chat message", "com.example.chat"))
        assertEquals("", TitleSanitizer.sanitizeTitle("https://example.com/reset?token=abc", "com.android.chrome"))
    }

    @Test
    fun sanitizeTitle_suppressesPasswordManagersAndTruncatesSafely() {
        assertEquals("", TitleSanitizer.sanitizeTitle("Vault", "com.x8bit.bitwarden"))
        assertEquals("", TitleSanitizer.sanitizeTitle("Main", "keepass2android.keepass2android"))

        val longSafeTitle = "A".repeat(80)
        val sanitized = TitleSanitizer.sanitizeTitle(longSafeTitle, "com.example.reader")
        assertEquals(TitleSanitizer.MAX_TITLE_LENGTH, sanitized.length)
    }

    @Test
    fun ignorePackageAndDisallowedNodes_workAsExpected() {
        assertTrue(TitleSanitizer.shouldIgnorePackage("com.android.systemui"))
        assertTrue(TitleSanitizer.shouldIgnorePackage("com.google.android.inputmethod.latin"))
        assertTrue(TitleSanitizer.shouldIgnorePackage("com.google.android.permissioncontroller"))
        assertFalse(TitleSanitizer.shouldIgnorePackage("com.example.notes"))

        assertTrue(TitleSanitizer.isIgnoredWindowClass("android.widget.Toast\$TN"))
        assertTrue(TitleSanitizer.isIgnoredWindowClass("android.widget.PopupWindow\$PopupBackgroundView"))
        assertTrue(TitleSanitizer.isIgnoredWindowClass("com.android.systemui.volume.VolumeDialog"))
        assertFalse(TitleSanitizer.isIgnoredWindowClass("com.example.MainActivity"))

        assertTrue(TitleSanitizer.isDisallowedNodeClass("android.widget.EditText"))
        assertTrue(TitleSanitizer.isDisallowedNodeClass("androidx.recyclerview.widget.RecyclerView"))
        assertFalse(TitleSanitizer.isDisallowedNodeClass("android.widget.TextView"))
    }
}
