package com.chronos.ai

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chronos.ai.ui.schedule.configureSchoolBrowser
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated device checks. Does not send network requests, open outside apps, or ring alarms. */
@RunWith(AndroidJUnit4::class)
class SchoolDeviceTest : SchoolMigrationChecks() {
    @Test fun embeddedPortalCannotOpenFilesOrThirdPartyCookies() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context: Context = instrumentation.targetContext
        check(context.packageName.endsWith(".preview")) { "Run device checks in the preview variant only" }
        instrumentation.runOnMainSync {
            val web = WebView(context)
            try {
                web.configureSchoolBrowser()
                assertFalse(web.settings.allowContentAccess)
                assertFalse(web.settings.allowFileAccess)
                assertFalse(web.settings.javaScriptCanOpenWindowsAutomatically)
                assertFalse(CookieManager.getInstance().acceptThirdPartyCookies(web))
                assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, web.settings.mixedContentMode)
            } finally { web.destroy() }
        }
    }
}
