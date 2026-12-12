package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.LocalTerminalEngine
import com.example.domain.model.AiContributor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches MCP Studio`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("MCP Studio", appName)
    }

    @Test
    fun `terminal engine confines workspace paths and computes unified diff`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = LocalTerminalEngine(context)

        engine.writeWorkspaceFile("proj_alpha", "src/App.kt", "fun main() {\n  println(\"v1\")\n}\n")
        val content = engine.readWorkspaceFile("proj_alpha", "src/App.kt")
        assertTrue(content.contains("println(\"v1\")"))

        var escapedBlocked = false
        try {
            engine.resolveSafePath("proj_alpha", "../../etc/passwd")
        } catch (_: IllegalArgumentException) {
            escapedBlocked = true
        }
        assertTrue(escapedBlocked)

        assertTrue(engine.isDestructiveCommand("rm -rf /tmp/test"))
        assertFalse(engine.isDestructiveCommand("ls -la"))

        val diff = LocalTerminalEngine.computeUnifiedDiff(
            "src/App.kt",
            "val x = 1",
            "val x = 2"
        )
        assertTrue(diff.contains("- val x = 1"))
        assertTrue(diff.contains("+ val x = 2"))
    }

    @Test
    fun `contributor profile starts unrated and reflects actual outcomes`() {
        val fresh = AiContributor(id = "c1", name = "Gemini 4 Hydrogen")
        assertEquals(0, fresh.successRatePercent)
        assertEquals(0.0, fresh.averageRating, 0.01)

        val evaluated = fresh.copy(
            tasksCompleted = 4,
            tasksSucceeded = 3,
            tasksFailed = 1,
            totalRatingPoints = 18,
            ratingCount = 4
        )
        assertEquals(75, evaluated.successRatePercent)
        assertEquals(4.5, evaluated.averageRating, 0.01)
    }
}
