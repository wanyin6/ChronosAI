package com.chronos.ai

import android.app.Application
import android.webkit.WebView
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.chronos.ai.data.local.security.*
import com.chronos.ai.di.AppContainer
import com.chronos.ai.ui.schedule.CourseImportScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import androidx.compose.ui.platform.LocalView
import androidx.core.view.descendants

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SchoolPortalTest {
    @get:Rule val ui = createComposeRule()
    private val a = "https://a.example.edu.cn:8443/jwglxt/xtgl/login.html"
    private val b = "https://b.example.edu.cn/login"

    @Test fun standardShortcutKeepsSchoolPortAndLegacyCookieRequiresMatchingSchool() {
        val schedule = requireNotNull(schoolScheduleLinkFor(a))
        assertTrue(schedule.startsWith("https://a.example.edu.cn:8443/jwglxt/kbcx/"))
        assertNull(schoolScheduleLinkFor(b + "?next=/jwglxt/"))
        assertEquals("", validSchoolSchedule(b, schedule))
        assertEquals(schedule, validSchoolSchedule(a, null))
        assertTrue(schoolSessionMatches(a, schedule, null))
        assertFalse(schoolSessionMatches(b, schedule, null))
        assertFalse(schoolSessionMatches(a, schedule, schoolOrigin(b)))
        assertFalse(sameHttpsOrigin(a, a.replace(":8443", "")))
        assertFalse(sameHttpsOrigin(a, a.replace("//", "//user@")))
        assertFalse(sameHttpsOrigin(a, a.replace("https:", "http:")))
    }

    @Test fun lateSchoolCallbackCannotChangeTheNewSchedule() = runBlocking {
        val prefs = AppContainer(ApplicationProvider.getApplicationContext()).appPreferences
        prefs.setSchoolPortalUrl(a)
        prefs.saveSchoolSession(a, "", schoolScheduleLinkFor(a))
        prefs.setSchoolPortalUrl(b)
        assertTrue(runCatching { prefs.saveSchoolSession(a, "", a) }.isFailure)
        assertTrue(runCatching { prefs.saveSchoolSession(b, "", a) }.isFailure)
        assertEquals("", prefs.getConfig().courseScheduleUrl)
        assertEquals(b, prefs.getConfig().schoolPortalUrl)
        assertEquals("", prefs.getConfig().schoolCookie)
    }

    @Test fun reopeningCustomZhengfangDoesNotLoadBuiltInPortal() {
        val app = AppContainer(ApplicationProvider.getApplicationContext())
        lateinit var root: android.view.View
        ui.setContent {
            root = LocalView.current
            MaterialTheme {
                CourseImportScreen(app.aiOrchestrator, app.courseImportParser, app.courseSyncEngine,
                    app.scheduleRepository, app.appPreferences, a) {}
            }
        }
        ui.onNodeWithText("网页登录").performClick()
        ui.waitForIdle()
        val web: WebView = ui.runOnIdle {
            (root.rootView as android.view.ViewGroup).descendants.filterIsInstance<WebView>().first()
        }
        ui.runOnIdle {
            assertEquals(a, shadowOf(web).lastLoadedUrl)
            assertFalse(web.settings.allowFileAccess)
            assertFalse(web.settings.allowContentAccess)
            assertFalse(web.settings.javaScriptCanOpenWindowsAutomatically)
            web.webViewClient.onPageStarted(web, b, null)
        }
        ui.onNodeWithText("已阻止跳转", substring = true).assertExists()
        ui.onNodeWithText("直达课表页").performClick()
        ui.runOnIdle { assertEquals(schoolScheduleLinkFor(a), shadowOf(web).lastLoadedUrl) }
    }
}
