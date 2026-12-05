package ma.marqicci.daybook

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.app.NotificationManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.*
import org.junit.runner.RunWith
import org.threeten.bp.*
import org.json.JSONObject
import java.util.Locale
import kotlinx.coroutines.asCoroutineDispatcher
import org.threeten.bp.format.TextStyle

@RunWith(AndroidJUnit4::class)
class DeviceChecks {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    val ctx:Context get()=ApplicationProvider.getApplicationContext()
    val sample="An offline premise survives an Android process restart."
    fun openJournal(){ui.waitUntil(10000){ctx.book.ready.value};ui.onNodeWithText("Continue journal",substring=true).performClick()}

    private fun openStudio() {
        ui.waitUntil(10000) { ctx.book.ready.value }
        ui.onNodeWithText("Workflows").performScrollTo().performClick()
    }

    @Test fun adaptiveRunUsesEvidenceAndRecoversFromToolFailure() = kotlinx.coroutines.runBlocking {
        val actions = listOf("search", "feed_releases", "writer", "reviewer", "writer", "finish").iterator()
        val steps = mutableListOf<AgentStep>()
        val goal = "Summarize releases"
        val runtime = object : AgentRuntime {
            override suspend fun choose(instruction: String, input: String, options: List<String>): String {
                val next = actions.next()
                Assert.assertTrue("$next must be available in $options", next in options)
                if (next == "feed_releases") Assert.assertTrue(input.contains("test outage"))
                if (next == "reviewer") Assert.assertTrue(input.contains("version two"))
                return next
            }
            override suspend fun write(instruction: String, input: String, limit: Int): String {
                if (instruction.contains("search query")) { Assert.assertEquals(goal, input); return "release news" }
                Assert.assertTrue(input.contains("version two"))
                return "Reviewed version two"
            }
            override suspend fun read(id: String, query: String): String {
                if (id == "search") { Assert.assertEquals("release news", query); error("test outage") }
                Assert.assertEquals("feed_releases", id)
                return "version two"
            }
        }
        val result = runAgents(goal, mapOf("search" to "Search", "feed_releases" to "Releases"), runtime, {}, { steps.add(it) })
        Assert.assertEquals("Reviewed version two", result)
        Assert.assertEquals(listOf("search", "feed_releases", "writer", "reviewer", "writer"), steps.map { it.id })
        Assert.assertFalse(steps.first().ok)
    }

    @Test fun agentSetupAndHandoffs() {
        openStudio()
        ui.onNodeWithText("Run a goal with agents").performScrollTo().performClick()
        ui.onNodeWithText("Run on phone").assertIsNotEnabled()
        ui.onNodeWithText("Tools · Offline").performScrollTo().performClick()
        ui.onNodeWithText("Compact screen spacing").performScrollTo().performClick()
        Assert.assertEquals("compact", ctx.book.get("meta", "", "layout"))
        ui.onNodeWithText("Compact screen spacing").performScrollTo().performClick()
        ui.onNodeWithText("Done").performClick()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("Run a goal").assertExists()
        val draft = calendarDraft(LocalDate.of(2026, 12, 5), "Project review", "Bring notes")
        Assert.assertEquals(Intent.ACTION_INSERT, draft.action)
        Assert.assertEquals("Project review", draft.getStringExtra(android.provider.CalendarContract.Events.TITLE))
        Assert.assertEquals(1500, timerSeconds("Set a 25 minute timer"))
        Assert.assertNull(timerSeconds("Time two things, 5 minutes and 3 seconds"))
    }

    @Test fun largerModelRoutesOffline() = kotlinx.coroutines.runBlocking {
        val model = ctx.book.largerModel
        val staged = java.io.File(ctx.cacheDir, "qwen-test.gguf")
        ui.runOnIdle { model.install(Uri.fromFile(staged)) }
        ui.waitUntil(180000) { model.status.value.ready || model.status.value.error.isNotEmpty() }
        Assert.assertTrue(model.status.value.error, model.status.value.ready)
        val choice = model.choose("Pick the requested action.", "Write a draft. Choose writer.", listOf("writer", "reviewer"))
        Assert.assertTrue(choice in listOf("writer", "reviewer"))
        val text = model.generate("Reply in one word.", "What is the capital city of France?", 20)
        Assert.assertTrue("Qwen output: $text", text.contains("Paris", ignoreCase = true))
        staged.delete()
        Unit
    }

    @Test fun agentGoalRunsOffline() {
        openStudio()
        ui.runOnIdle { ctx.book.put("meta", "", "agentModel", "small") }
        ui.onNodeWithText("Run a goal with agents").performScrollTo().performClick()
        val goal = "Write a short checklist for organizing lecture notes."
        ui.onNodeWithText("What do you want to accomplish?").performScrollTo().performTextReplacement(goal)
        ui.onNodeWithText("Run on phone").performScrollTo().performClick()
        val book = ctx.book
        fun record() = book.rows("agent").map { JSONObject(it.body) }.firstOrNull { it.getString("goal") == goal }
        ui.waitUntil(360000) { record()?.getString("state")?.let { it != "running" } == true }
        val saved = requireNotNull(record())
        Assert.assertEquals(saved.optString("error"), "done", saved.getString("state"))
        Assert.assertTrue(saved.getString("answer").isNotBlank())
        Assert.assertTrue(saved.arr("steps").length() in 1..6)
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText(saved.getString("answer")).assertExists()
    }

    @Test fun captureWorkflowJourney() {
        openStudio()
        ui.onNodeWithText("Design a workflow").assertIsDisplayed()
        capture("studio")
        ui.onNodeWithText("Design a workflow").performClick()
        ui.onNodeWithText("Workflow name").assertIsDisplayed()
        capture("designer")
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test fun onDemandAfterClearingWeekdays() {
        openStudio()
        ui.onNodeWithText("Design a workflow").performClick()
        ui.onNodeWithText("Workflow name").performScrollTo().performTextReplacement("On demand only")
        ui.onNodeWithText("Step 1").performScrollTo().performTextReplacement("Field notes")
        ui.onNodeWithText("Repeat on schedule").performScrollTo().performClick()
        for (day in DayOfWeek.values()) {
            val name = day.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
            ui.onNodeWithText(name).performScrollTo().performClick()
        }
        ui.onNodeWithText("Repeat on schedule").performScrollTo().performClick()
        ui.onNodeWithText("Save workflow").assertIsEnabled().assertIsDisplayed().performClick()
        val rules = ctx.book.prefs().getJSONObject("schedule")
        val id = rules.namesList().single { rules.getJSONObject(it).optString("title") == "On demand only" }
        Assert.assertFalse(rules.getJSONObject(id).getBoolean("enabled"))
        Assert.assertEquals(everyDay, rules.getJSONObject(id).weekdays())
        ctx.book.settings { it.getJSONObject("schedule").remove(id) }
    }

    @Test fun workflowStudioRoundTrip() {
        val book = ctx.book
        ui.waitUntil(10000) { book.ready.value }
        ui.onNodeWithText("Workflows").performScrollTo().performClick()
        ui.onNodeWithText("Design a workflow").performScrollTo().performClick()
        ui.onNodeWithText("Workflow name").performScrollTo().performTextReplacement("Shift handoff")
        ui.onNodeWithText("Step 1").performScrollTo().performTextReplacement("Shift notes")
        ui.onNodeWithText("Add step").performScrollTo().performClick()
        ui.onNodeWithText("Step 2").performScrollTo().performTextReplacement("Extract outstanding work")
        ui.onNodeWithText("Add step").performScrollTo().performClick()
        ui.onNodeWithText("Step 3").performScrollTo().performTextReplacement("List follow-up checks")
        ui.onNodeWithText("Save workflow").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Start run for Shift handoff").performScrollTo().performClick()
        ui.onNodeWithText("Shift notes").performScrollTo().performTextReplacement("Motor 3 needs alignment.")
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("← Workflows").performScrollTo().assertIsDisplayed()
        capture("run")
        ui.onNodeWithText("← Workflows").performClick()
        val schedule = book.prefs().getJSONObject("schedule")
        val id = schedule.namesList().single { schedule.getJSONObject(it).optString("title") == "Shift handoff" }
        Assert.assertFalse(schedule.getJSONObject(id).getBoolean("enabled"))
        val date = today(book.prefs()).toString()
        book.flush()
        val row = book.db.pages().all().single { it.shelf == "session" && it.item == id && it.day == date }
        Assert.assertFalse(ActivitySession.read(row.body).scheduled)
        Assert.assertEquals("Motor 3 needs alignment.", ActivitySession.read(row.body).answers.first())
        Assert.assertTrue(book.markdown(date).contains("Motor 3 needs alignment."))
    }

    @Test fun workflowChainingAndValidation() = kotlinx.coroutines.runBlocking {
        val oldRun = """{"title":"Existing run","time":"09:00","prompts":["Input"],"answers":["Notes"],"complete":false}"""
        Assert.assertTrue(ActivitySession.read(oldRun).scheduled)
        val base = ActivitySession("Lab", "12:00", listOf("Input","Measure","Saved note","Next check"),
            listOf("Bench A","","Keep this",""), false)
        val calls = mutableListOf<String>()
        val result = draftRemaining(base, {}) { _, input ->
            calls.add(input)
            if (calls.size == 1) "Measure resistance" else "Review resistance"
        }
        Assert.assertEquals(2, calls.size)
        Assert.assertTrue(calls.last().contains("Measure resistance"))
        Assert.assertTrue(calls.last().contains("Keep this"))
        Assert.assertEquals(listOf("Bench A","Measure resistance","Keep this","Review resistance"), result.answers)
        Assert.assertEquals("", base.answers[1])
        Assert.assertEquals(listOf("Record notes","Name next action"), readProposedSteps("Steps:\n1. Record notes\n2. Name next action"))
        Assert.assertTrue(runCatching { readProposedSteps("1. Same\n2. Same") }.isFailure)
    }

    @Test fun cancelledInstallCanRetry() {
        val directory = java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "model-cancel-").toFile()
        val context = object : android.content.ContextWrapper(ctx) {
            override fun getNoBackupFilesDir() = directory
        }
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val release = java.util.concurrent.CountDownLatch(1)
        val dispatcher = executor.asCoroutineDispatcher()
        val invalid = java.io.File(directory, "incomplete.gguf").apply { writeText("incomplete") }
        try {
            executor.execute { release.await(10, java.util.concurrent.TimeUnit.SECONDS) }
            val model = PhoneModel(context, dispatcher)
            ui.runOnIdle {
                model.install(Uri.fromFile(invalid))
                Assert.assertEquals(0, model.status.value.copiedMB)
                model.cancelInstall()
            }
            release.countDown()
            ui.waitUntil(10000) { model.status.value.copiedMB == null }
            Assert.assertFalse(model.status.value.ready)
            Assert.assertEquals("", model.status.value.error)
            ui.runOnIdle { model.install(Uri.fromFile(invalid)) }
            ui.waitUntil(10000) { model.status.value.error.contains("verification failed") }
            Assert.assertFalse(java.io.File(directory, "smollm2-360m-q4km.gguf.part").exists())
        } finally {
            release.countDown()
            dispatcher.close()
            invalid.delete()
            directory.delete()
        }
    }

    @Test fun realPhoneModelWorksOffline() {
        val b = ctx.book
        ui.waitUntil(10000) { b.ready.value }
        val network = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        Assert.assertNull(network.activeNetwork)
        val model = b.phoneModel
        Assert.assertFalse(model.status.value.ready)
        val wrong = java.io.File(ctx.cacheDir, "wrong.gguf").apply { writeText("truncated") }
        ui.runOnIdle { model.install(Uri.fromFile(wrong)) }
        ui.waitUntil(10000) { model.status.value.error.contains("verification failed") }
        val source = java.io.File(ctx.cacheDir, "pappap-smollm2.gguf")
        ui.runOnIdle { model.install(Uri.fromFile(source)) }
        ui.waitUntil(90000) { model.status.value.ready || model.status.value.error.isNotEmpty() }
        Assert.assertTrue(model.status.value.error, model.status.value.ready)
        val reply = kotlinx.coroutines.runBlocking {
            b.phoneModel.generate("Answer in one word.", "What is the capital city of France?", 20)
        }
        Assert.assertTrue("Model response was: " + reply, reply.contains("Paris", ignoreCase = true))
        ui.onNodeWithText("Workflows").performScrollTo().performClick()
        ui.onNodeWithText("Design a workflow").performScrollTo().performClick()
        ui.onNodeWithText("Design from a goal").performScrollTo().performClick()
        val goal = ui.onNodeWithText("What should this workflow help you do?")
        goal.performScrollTo().performTextReplacement("Organize my reading for an exam.")
        ui.onNodeWithText("Propose steps").performScrollTo().performClick()
        goal.performScrollTo().performTextReplacement("Turn my meeting notes into a list of tasks with owners.")
        ui.waitUntil(30000) { ui.onAllNodesWithText("Propose steps").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Use these steps").assertDoesNotExist()
        ui.onNodeWithText("Propose steps").performScrollTo().performClick()
        ui.waitUntil(180000) { ui.onAllNodesWithText("Use these steps").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Use these steps").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Discard changes").performClick()
        val p = b.prefs().getJSONObject("schedule")
        val id = p.namesList().single { p.getJSONObject(it).optString("title") == "Shift handoff" }
        val date = today(b.prefs()).toString()
        ui.onNodeWithContentDescription("Resume run for Shift handoff").performScrollTo().performClick()
        ui.onNodeWithText("Draft remaining steps").performScrollTo().performClick()
        ui.onNodeWithText("Stop generation").performScrollTo().performClick()
        ui.waitUntil(30000) { ui.onAllNodesWithText("Draft remaining steps").fetchSemanticsNodes().isNotEmpty() }
        Assert.assertTrue(ActivitySession.read(b.get("session", date, id)).answers.drop(1).all { it.isBlank() })
        ui.onNodeWithText("Draft remaining steps").performScrollTo().performClick()
        ui.waitUntil(180000) { ui.onAllNodesWithText("Apply to this run").fetchSemanticsNodes().isNotEmpty() }
        val before = ActivitySession.read(b.get("session", date, id))
        Assert.assertTrue(before.answers.drop(1).all { it.isBlank() })
        val edited = "Check alignment with the next shift."
        ui.onNode(hasSetTextAction() and hasText("List follow-up checks") and hasAnyAncestor(isDialog()))
            .performScrollTo().performTextReplacement(edited)
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText(edited).assertExists()
        ui.onNodeWithText("Discard").performClick()
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNodeWithText("Apply to this run").assertIsDisplayed().performClick()
        Assert.assertEquals(edited, ActivitySession.read(b.get("session", date, id)).answers.last())
        ui.waitUntil(5000) { ActivitySession.read(b.get("session", date, id)).answers.all { it.isNotBlank() } }
        Assert.assertEquals(before.answers.first(), ActivitySession.read(b.get("session", date, id)).answers.first())
    }

    @Test fun templateEditingSurvivesRecreation() {
        openStudio()
        ui.onNodeWithText("Browse templates").performScrollTo().performClick()
        ui.onNodeWithText("Meeting").performScrollTo().performClick()
        fun chooseStepAction(label: String) {
            ui.onNodeWithContentDescription("Options for step 3").performScrollTo().assertIsDisplayed().performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(label).assertIsDisplayed().performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty() }
        }
        chooseStepAction("Move up")
        chooseStepAction("Remove step")
        ui.onNodeWithText("Workflow name").performScrollTo().performTextReplacement("Weekly review")
        ui.onNodeWithText("Add step").performScrollTo().performClick()
        ui.onNodeWithText("Step 3").performScrollTo().performTextReplacement("Meeting notes")
        ui.onNodeWithText("Save workflow").assertIsNotEnabled()
        ui.onNodeWithText("Give step 3 a distinct instruction.").assertIsDisplayed()
        ui.onNodeWithText("Step 3").performTextReplacement("Ask for progress")
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("Weekly review").assertExists()
        ui.onNodeWithText("Ask for progress").assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNodeWithText("Save workflow").assertIsDisplayed().performClick()
        val rules = ctx.book.prefs().getJSONObject("schedule")
        val id = rules.namesList().single { rules.getJSONObject(it).optString("title") == "Weekly review" }
        Assert.assertEquals(listOf("Meeting notes","List owners and next actions","Ask for progress"), rules.getJSONObject(id).arr("prompts").texts())
        ui.onNodeWithTag("run-$id").performScrollTo().performClick()
        ui.onNodeWithText("Meeting notes").performScrollTo().performTextReplacement("Friday delivery confirmed")
        ui.onNodeWithText("Mark complete").performScrollTo().performClick()
        ui.onNodeWithText("← Workflows").performScrollTo().performClick()
        ui.onNodeWithContentDescription("View run for Weekly review").performScrollTo().performClick()
        ui.onNodeWithText("Friday delivery confirmed").assertExists()
        ui.onNodeWithText("Reopen session").performScrollTo().performClick()
        ui.onNodeWithText("← Workflows").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Resume run for Weekly review").performScrollTo().assertIsDisplayed()
        capture("library")
    }

    @Test fun saveWithKeyboardVisible() {
        openStudio()
        ui.onNodeWithText("Meeting").performScrollTo().performClick()
        val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand(command)).bufferedReader().use { it.readText() }
        fun hasFocus() = ui.runOnUiThread { ui.activity.window.decorView.hasWindowFocus() }
        fun captureDisplay() {
            val screenshot = checkNotNull(automation.takeScreenshot())
            java.io.File(ctx.cacheDir, "ui-keyboard.png").outputStream().use {
                check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
            screenshot.recycle()
        }
        fun tapOnScreen(node: SemanticsNodeInteraction) {
            node.assertIsDisplayed()
            val center = node.fetchSemanticsNode().boundsInWindow.center
            shell("input tap ${center.x.toInt()} ${center.y.toInt()}")
        }
        try {
            ui.waitUntil(15000) {
                if (hasFocus()) return@waitUntil true
                val window = automation.rootInActiveWindow ?: return@waitUntil false
                // A cold-boot launcher ANR can cover the app even though Compose receives test events.
                val launcherNames = listOf("Quickstep", "Pixel Launcher", "Launcher3", "Launcher")
                val launcherDialog = window.packageName == "android" && launcherNames.any { name ->
                    window.findAccessibilityNodeInfosByText(name).any { node ->
                        val message = node.text?.toString().orEmpty()
                        message.contains("isn't responding") || message.contains("keeps stopping")
                    }
                }
                if (launcherDialog) {
                    window.findAccessibilityNodeInfosByViewId("android:id/aerr_close").firstOrNull()
                        ?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                }
                false
            }
            val name = ui.onNodeWithText("Workflow name")
            name.performScrollTo()
            tapOnScreen(name)
            name.assertIsFocused()
            ui.waitUntil(15000) {
                ui.runOnUiThread {
                    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(ui.activity.window.decorView)
                    insets?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
                }
            }
            name.performTextReplacement("Keyboard capture")
            val save = ui.onNodeWithText("Save workflow")
            save.assertIsDisplayed().assertIsEnabled()
            captureDisplay()
            tapOnScreen(save)
            ui.waitUntil(5000) {
                ui.onAllNodesWithContentDescription("Start run for Keyboard capture").fetchSemanticsNodes().isNotEmpty()
            }
        } catch (failure: Throwable) {
            captureDisplay()
            val focus = shell("dumpsys window windows").lineSequence().filter {
                it.contains("mCurrentFocus") || it.contains("mFocusedApp") || it.contains("imeInputTarget")
            }.take(8).joinToString("\n")
            val ime = shell("dumpsys input_method").lineSequence().filter {
                it.contains("mCurMethodId=") || it.contains("mInputShown=") || it.contains("mImeFocusedWindow")
            }.take(8).joinToString("\n")
            val tracking = shell("logcat -d -t 800 -s ImeTracker:I").lines().takeLast(15).joinToString("\n")
            throw AssertionError("Screen tap failed. App window focused: ${hasFocus()}\n$focus\n$ime\n$tracking", failure)
        }
        ctx.book.settings { prefs ->
            val rules = prefs.getJSONObject("schedule")
            rules.remove(rules.namesList().single { rules.getJSONObject(it).optString("title") == "Keyboard capture" })
        }
    }

    @Test fun landscapeEditorKeepsSteps() {
        openStudio()
        ui.onNodeWithText("Design a workflow").performClick()
        ui.onNodeWithText("Workflow name").performScrollTo().performTextReplacement("Landscape review")
        ui.onNodeWithText("Step 1").performScrollTo().performTextReplacement("Initial notes")
        try {
            ui.activityRule.scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            ui.waitUntil(15000) { ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
            ui.onNodeWithText("Initial notes").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Save workflow").assertIsDisplayed().performTouchInput { click() }
            ui.onNodeWithContentDescription("Start run for Landscape review").assertExists()
        } finally {
            ui.activityRule.scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
    }

    @Test fun editorLimitsAndDiscard() {
        openStudio()
        ui.onNodeWithText("Design a workflow").performScrollTo().performClick()
        ui.onNodeWithText("Save workflow").assertIsNotEnabled()
        ui.onNodeWithText("Workflow name").performScrollTo().performTextReplacement("Do not save this")
        repeat(7) { ui.onNodeWithText("Add step").performScrollTo().performClick() }
        ui.onNodeWithText("Add step").assertIsNotEnabled()
        ui.onNodeWithText("Step 8").assertExists()
        ui.onNodeWithContentDescription("Options for step 1").performScrollTo().performClick()
        ui.onNodeWithText("Move up").assertIsNotEnabled()
        ui.onNodeWithText("Move down").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Discard changes").performClick()
        val rules = ctx.book.prefs().getJSONObject("schedule")
        Assert.assertFalse(rules.namesList().any { rules.getJSONObject(it).optString("title") == "Do not save this" })
    }

    @Test fun startingRunPersistsEvenBeforeTyping() {
        val b = ctx.book
        ui.waitUntil(10000) { b.ready.value }
        val day = today(b.prefs())
        val id = b.saveActivityRule(null, "Weekend inspection", "08:17", setOf(day.plusDays(1).dayOfWeek.value),
            listOf("Inspect panel", "Record faults"), true)
        try {
            openStudio()
            ui.onNodeWithContentDescription("Start run for Weekend inspection").performScrollTo().performClick()
            ui.onNodeWithText("← Workflows").performScrollTo().performClick()
            ui.activityRule.scenario.recreate()
            ui.onNodeWithContentDescription("Resume run for Weekend inspection").performScrollTo().performClick()
            val row = b.get("session", day.toString(), id)
            Assert.assertTrue("Starting a run must persist its dated snapshot", row.isNotEmpty())
            val session = ActivitySession.read(row)
            Assert.assertFalse("A run started off its scheduled weekday is on demand", session.scheduled)
            Assert.assertTrue(session.answers.all { it.isEmpty() })
            Assert.assertTrue(b.markdown(day.toString()).contains("Weekend inspection · On demand"))
        } finally {
            b.rows("session", day.toString()).filter { it.item == id }.forEach(b::remove)
            b.settings { it.getJSONObject("schedule").remove(id) }
        }
    }

    @Test fun historicalRunSurvivesDefinitionChanges() {
        val b = ctx.book
        ui.waitUntil(10000) { b.ready.value }
        val date = today(b.prefs()).toString()
        val id = "activity-historical-regression"
        val saved = ActivitySession("Bench inspection", "08:17", listOf("Original checklist"),
            listOf("Fuse checked"), true, true)
        val fillers = (1..4).map { "activity-history-filler-$it" }
        try {
            b.put("session", date, id, saved.json())
            b.settings { prefs ->
                val rules = prefs.getJSONObject("schedule")
                (fillers + id).forEach { key ->
                    rules.put(key, JSONObject().put("title", if (key == id) "Replacement checklist" else key)
                        .put("time", "11:52").put("enabled", false).put("prompts", org.json.JSONArray(listOf("Updated step"))))
                }
            }
            openStudio()
            ui.onNodeWithText("Search workflows").performScrollTo().performTextReplacement("Original checklist")
            ui.onNodeWithContentDescription("View run for Bench inspection").performScrollTo().performClick()
            ui.onNodeWithText("Fuse checked").assertExists()
            ui.onNodeWithText("← Workflows").performScrollTo().performClick()
            b.settings { it.getJSONObject("schedule").remove(id) }
            ui.activityRule.scenario.recreate()
            ui.onNodeWithContentDescription("View run for Bench inspection").performScrollTo().performClick()
            ui.onNodeWithText("Fuse checked").assertExists()
            Assert.assertEquals(saved, ActivitySession.read(b.get("session", date, id)))
        } finally {
            b.rows("session", date).filter { it.item == id }.forEach(b::remove)
            b.settings { prefs -> (fillers + id).forEach { prefs.getJSONObject("schedule").remove(it) } }
        }
    }

    @Test fun librarySearchAndRecovery() {
        val b = ctx.book
        ui.waitUntil(10000) { b.ready.value }
        val ids = (1..6).map { "activity-search-check-$it" }
        try {
            b.settings { prefs ->
                val rules = prefs.getJSONObject("schedule")
                ids.forEachIndexed { i, id ->
                    rules.put(id, JSONObject().put("title", "Project " + (i + 1)).put("enabled", false)
                        .put("notify", false).put("time", "12:00")
                        .put("prompts",org.json.JSONArray(listOf("Notes", "Inspect motor ${i + 1}"))))
                }
            }
            openStudio()
            ui.onNodeWithText("Search workflows").performScrollTo().performTextReplacement("MOTOR 4")
            ui.onNodeWithTag("run-" + ids[3]).assertExists()
            ui.onNodeWithTag("run-" + ids[0]).assertDoesNotExist()
            ui.onNodeWithText("Search workflows").performTextReplacement("no-such-flow")
            ui.onNodeWithText("No workflows match", substring = true).assertExists()
            ui.onNodeWithText("Clear search").performScrollTo().performClick()
            ids.forEach { ui.onNodeWithTag("run-$it").assertExists() }
            ui.onNodeWithText("Search workflows").performScrollTo().performTextReplacement("motor 4")
            ui.onNodeWithContentDescription("Edit Project 4").performScrollTo().performClick()
            ui.onNodeWithText("Step 2").performScrollTo().performTextReplacement("Inspect a sensor")
            ui.onNodeWithText("Save workflow").performClick()
            ui.onNodeWithContentDescription("Start run for Project 4").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Clear search").assertDoesNotExist()
        } finally { b.settings { prefs -> ids.forEach { prefs.getJSONObject("schedule").remove(it) } } }
    }

    @Test fun compactLargeTypeWorkflow() {
        openStudio()
        ui.onNodeWithText("Design a workflow").performScrollTo().performClick()
        ui.onNodeWithText("Workflow name").performScrollTo().performTextReplacement("Daily discharge observations")
        ui.onNodeWithText("Step 1").performScrollTo().performTextReplacement("Record readings")
        ui.onNodeWithText("Add step").performScrollTo().performClick()
        ui.onNodeWithText("Step 2").performScrollTo().performTextReplacement("Summarize deviations")
        ui.activityRule.scenario.recreate()
        ui.waitUntil(10000) { runCatching { ui.onNodeWithText("Save workflow").assertIsDisplayed() }.isSuccess }
        capture("workflow-large")
        ui.onNodeWithText("Save workflow").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        ui.onNodeWithText("Save workflow").performClick()
        ui.onNodeWithContentDescription("Start run for Daily discharge observations").performScrollTo().performClick()
        ui.onNodeWithText("Record readings").performScrollTo().performTextReplacement("24 V")
        ui.onNodeWithText("1 of 2 steps filled").assertExists()
        ui.onNodeWithText("Mark complete").performScrollTo().performClick()
        ui.onNodeWithText("24 V").assertExists()
    }

    @Test fun verifyOfflineTransports(){
        val network=ctx.getSystemService(android.net.ConnectivityManager::class.java)
        ui.waitUntil(15000){network.activeNetwork==null}
    }

    @Test fun writeOffline(){
        openJournal()
        ui.onNodeWithText("What I studied").performScrollTo().performTextReplacement(sample)
        ui.waitUntil(10000){ ctx.book.get("draft",today(ctx.book.prefs()).toString(),"study")==sample && ctx.book.saved.value>=ctx.book.queued }
    }
    @Test fun readAfterForceStop(){
        openJournal()
        ui.onNodeWithText(sample).assertExists()
    }
    @Test fun editScheduleAndRetryBell(){
        val b=ctx.book;ui.waitUntil(10000){b.ready.value}
        val now=ZonedDateTime.now(ZoneId.of(b.prefs().getString("zone"))).withSecond(0).withNano(0)
        b.settings {it.getJSONObject("schedule").getJSONObject("weather").put("time","11:47")}
        val a=activities(b).single{it.id=="weather"}
        Assert.assertEquals(LocalTime.of(11,47),a.next(now)!!.toLocalTime())
        b.settings {it.getJSONObject("schedule").getJSONObject("weather").put("enabled",false)}
        Assert.assertFalse(activities(b).any{it.id=="weather"})
        val id=uid();val d=now.toLocalDate().toString()
        b.put("reminder",d,id,JSONObject().put("title","Test reminder").put("time",now.toLocalTime().toString()).put("notify",true).toString());b.flush()
        val event=Intent(ctx,Bell::class.java).setData(Uri.parse("marqicci://alarm/$id")).putExtra("at",now.toInstant().toEpochMilli())
        repeat(2){ctx.sendBroadcast(event)}
        val nm=ctx.getSystemService(NotificationManager::class.java)
        ui.waitUntil(10000){nm.activeNotifications.count { it.tag==id+d }==1}
        Bells.background.submit { }.get()
        Assert.assertEquals(1,b.db.pages().all().count { it.shelf=="delivered" && it.day==d && it.item==id })
        Assert.assertEquals(1,nm.activeNotifications.count { it.tag==id+d })
    }
    @Test fun import28Days(){
        val plan=(1..28).joinToString("\n"){"## Day $it\nInvestigate argument $it.\n"}
        Assert.assertEquals(28,parseCurriculum(plan).size)
        Assert.assertTrue(parseCurriculum(plan).last().contains("argument 28"))
    }

    @Test fun createProjectSessionOffline(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        ui.onNodeWithText("Schedule").performClick()
        ui.onNodeWithText("Add recurring activity").performScrollTo().performClick()
        ui.onNodeWithText("Project",useUnmergedTree=false).performClick()
        ui.onNodeWithText("Activity name").performScrollTo().performTextReplacement("Bench experiment")
        val day=today(b.prefs())
        val skipped=day.plusDays(1).dayOfWeek
        ui.onNodeWithText(skipped.getDisplayName(TextStyle.SHORT,Locale.ENGLISH)).performScrollTo().performClick()
        ui.onNodeWithText("Create activity").performScrollTo().performClick()
        ui.waitUntil(5000){ui.onAllNodesWithTag("nav-0").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithText("Bench experiment").performScrollTo().performClick()
        ui.onNodeWithText("What I tried").performScrollTo().performTextReplacement("Measured five step responses.")
        val id=activities(b).single{it.title=="Bench experiment"}.id
        Assert.assertFalse(skipped.value in activities(b).single{it.id==id}.weekdays)
        ui.waitUntil(10000){b.get("session",day.toString(),id).contains("five step responses") && b.saved.value>=b.queued}
        val persisted=b.db.pages().all().single { it.shelf=="session" && it.day==day.toString() && it.item==id }
        Assert.assertTrue(ActivitySession.read(persisted.body).answers.contains("Measured five step responses."))
    }

    @Test fun resumeAndCompleteAfterRestart(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs())
        val id=activities(b).single{it.title=="Bench experiment"}.id
        val prior=day.minusDays(1).toString()
        val snapshot=b.get("session",day.toString(),id)
        Assert.assertTrue("Missing saved measurements for "+day+"; sessions="+b.rows("session").map { it.day to ActivitySession.read(it.body).answers },snapshot.contains("five step responses"))
        b.put("session",prior,id,snapshot)
        b.settings { it.getJSONObject("schedule").getJSONObject(id)
            .put("title","New experiment").put("prompts",org.json.JSONArray(listOf("New question"))).put("enabled",false) }
        ui.onNodeWithText("Resume Bench experiment · "+prior).performScrollTo().performClick()
        ui.onNodeWithText("Measured five step responses.").assertExists()
        ui.onNodeWithText(nice(LocalDate.parse(prior),"EEEE, MMMM d, yyyy")+" · "+ActivitySession.read(snapshot).time)
            .assertExists("Expected session for "+prior+". Screen after opening: "+ui.onRoot().printToString())
        ui.onNodeWithText("Mark complete").performScrollTo().assertIsDisplayed().performClick()
        ui.waitForIdle()
        Assert.assertTrue("Expected completed session on "+prior+"; records="+b.rows("session").map { it.day to ActivitySession.read(it.body).complete },
            ActivitySession.read(b.get("session",prior,id)).complete)
        Assert.assertFalse(ActivitySession.read(b.get("session",day.toString(),id)).complete)
        Assert.assertTrue(b.markdown(prior).contains("### What I tried\n\nMeasured five step responses."))
        ui.onNodeWithText("← Agenda").performScrollTo().performClick()
        ui.onNodeWithText("Return to today").performScrollTo().performClick()
        ui.onNodeWithText("Resume Bench experiment · "+prior).assertDoesNotExist()
        ui.onNodeWithText("Bench experiment").performScrollTo().performClick()
        ui.onNodeWithText("What I tried").assertExists()
        ui.onNodeWithText("New question").assertDoesNotExist()
    }

    @Test fun nextWeeklyRunAndLegacyDaily(){
        val zone=ZoneId.of("Africa/Casablanca")
        val after=LocalDate.of(2026,11,27).atTime(10,0).atZone(zone)
        val rule=ActivityTime("lab","Lab",LocalTime.of(9,0),null,true,setOf(1,5))
        Assert.assertEquals(LocalDate.of(2026,11,30),rule.next(after)!!.toLocalDate())
        Assert.assertEquals(LocalDate.of(2026,11,28),rule.copy(weekdays=JSONObject().weekdays()).next(after)!!.toLocalDate())
        val legacy=ActivitySession.fromRule(JSONObject().put("title","Daily").put("time","09:00"), after.toLocalDate())
        Assert.assertTrue(legacy.scheduled)
        Assert.assertEquals(listOf("Notes","Next step"),legacy.prompts)
    }

    private fun capture(name:String){
        ui.waitForIdle()
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        try {
            java.io.File(ctx.cacheDir,"ui-"+name+".png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
        } finally { bitmap.recycle() }
    }

    @Test fun captureScreens(){
        ui.waitUntil(10000){ctx.book.ready.value}
        for((index,name) in listOf("today","schedule","brief","journal").withIndex()){
            ui.onNodeWithTag("nav-"+index).performClick()
            capture(name)
        }
        ui.onNodeWithText("Focus writing").performClick()
        capture("focus")
    }

    @Test fun largerDarkToday(){
        ui.waitUntil(10000){ctx.book.ready.value}
        ui.onNodeWithText("Continue journal").assertIsDisplayed()
        ui.onNodeWithTag("nav-3").assertIsDisplayed()
        capture("dark-large")
    }

    @Test fun focusedJournalUsesDraft(){
        openJournal()
        ui.onNodeWithText("Focus writing").performClick()
        ui.onNodeWithText(sample).assertExists()
        ui.onNodeWithText("How I studied it").assertDoesNotExist()
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithText("How I studied it").performScrollTo().performTextReplacement("Compared two arguments.")
        ui.waitUntil(10000){ctx.book.get("draft",today(ctx.book.prefs()).toString(),"method")=="Compared two arguments."}
        ui.onNodeWithText("Previous").assertIsDisplayed().performClick()
        ui.onNodeWithText(sample).assertExists()
        ui.onNodeWithText("All sections").performScrollTo().performClick()
        ui.onNodeWithText("Compared two arguments.").assertExists()
        ui.onNodeWithContentDescription("Journal tools").performScrollTo().performClick()
        ui.onNodeWithText("Export Markdown").assertExists()
    }

    @Test fun scheduleAndHourlyDisclosure(){
        ui.waitUntil(10000){ctx.book.ready.value}
        ui.onNodeWithTag("nav-1").performClick()
        ui.onNodeWithText("Notify on device").assertDoesNotExist()
        ui.onNodeWithText("Mohammedia weather").performClick()
        ui.onNodeWithText("Notify on device").assertExists()
        ui.onNodeWithText("Mohammedia weather").performClick()
        ui.onNodeWithText("Notify on device").assertDoesNotExist()
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithText("Mohammedia weather").performScrollTo().performClick()
        ui.onNodeWithText("00:00",substring=true).assertDoesNotExist()
        ui.onNodeWithText("Hourly forecast").performScrollTo().performClick()
        ui.onNodeWithText("00:00",substring=true).assertExists()
    }

    private fun reader()=ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    private fun assertReadingPosition(key:String, expected:Double){
        val action=ui.onNodeWithText("Save to journal")
        ui.waitForIdle()
        try {
            ui.waitUntil(8000){
                runCatching {
                    val axis=reader().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                    action.assertIsDisplayed()
                    kotlin.math.abs(axis.value()/axis.maxValue()-expected)<0.025
                }.getOrDefault(false)
            }
        } catch(failure:Throwable){
            val axis=runCatching {reader().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]}.getOrNull()
            throw AssertionError("Saved offset="+ctx.book.connection.getInt(key,0)+" saved range="+ctx.book.connection.getInt(key+".range",0)+
                " expected fraction="+expected+" actual offset="+axis?.value?.invoke()+" actual range="+axis?.maxValue?.invoke()+
                ". "+ui.onRoot().printToString(),failure)
        }
    }

    @Test fun resumeEditionAfterRestart(){
        val d=today(ctx.book.prefs()).toString()
        ui.waitUntil(10000){ctx.book.ready.value}
        ui.onNodeWithTag("nav-2").performClick()
        ui.onNodeWithText("Robotics").performScrollTo().performClick()
        ui.onNodeWithText("Save to journal").performScrollTo()
        reader().performSemanticsAction(SemanticsActions.ScrollBy){it(0f,10000f)}
        ui.onNodeWithText("Save to journal").assertIsDisplayed()
        val key="brief.position."+d+".Robotics"
        ui.waitUntil(10000){ctx.book.connection.getInt(key,0)>0 && ctx.book.connection.getInt(key,0)==ctx.book.connection.getInt(key+".range",-1)}
        val position=1.0
        ui.activityRule.scenario.recreate()
        assertReadingPosition(key,position)
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithTag("nav-2").performClick()
        assertReadingPosition(key,position)
    }

    @Test fun reopenBriefAfterProcessStop(){
        ui.waitUntil(10000){ctx.book.ready.value}
        val key="brief.position."+today(ctx.book.prefs())+".Robotics"
        val position=ctx.book.connection.getInt(key,0).toDouble()/ctx.book.connection.getInt(key+".range",1)
        Assert.assertEquals(1.0,position,0.025)
        ui.onNodeWithTag("nav-2").performClick()
        assertReadingPosition(key,position)
        if(ui.onAllNodesWithText("Edition start").fetchSemanticsNodes().isNotEmpty()){
            ui.onNodeWithText("Edition start").performClick()
        }
        ui.onNode(isSelectable() and hasText("Robotics")).performScrollTo().assertIsSelected()
    }

    @Test fun archiveFindsEssayOnlyDate(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).minusDays(13)
        val text="Constraint from the second experiment"
        b.put("essay","","archive-qa",JSONObject().put("title","Workshop notebook").put("body",text)
            .put("days",org.json.JSONArray(listOf(day.toString()))).toString())
        openJournal()
        ui.onNodeWithContentDescription("Find an entry").performClick()
        ui.onNodeWithText("Search entries, tags and notes").performTextReplacement(text)
        ui.onNode(hasText(day.toString(),substring=true) and hasClickAction()).performClick()
        ui.onNodeWithText(nice(day,"MMM d, yyyy")).assertExists()
        Assert.assertTrue(b.markdown(day.toString()).contains(text))
    }

    @Test fun passageExportRetainsReadingAndQuotedLines(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).minusDays(3).toString()
        val quote="Premise one\nPremise two"
        val source="https://plato.stanford.edu/entries/tarski-truth/"
        val note=JSONObject().put("quote",quote).put("kind","Find a follow-up reading")
            .put("snapshot",quote).put("section","study").put("response","Check the definition.").put("url",source)
        b.put("draft",day,"study",quote+"\nMy conclusion.")
        b.put("feedback",day,"qa-passage",note.toString())
        val md=b.markdown(day)
        Assert.assertTrue("Missing reading URL",md.contains(source))
        Assert.assertTrue("Every selected line should be quoted",md.contains("> Premise one\n> Premise two"))
        Assert.assertEquals(quote+"\nMy conclusion.",b.get("draft",day,"study"))
    }

    @Test fun datedBookmarksAndBeachObservations(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).toString()
        val story=b.reports(day).single { it.getString("kind")=="tech" }.arr("stories").objects().first {it.getString("topic")=="Robotics"}
        val id=identity(story.getString("url"))
        ui.onNodeWithTag("nav-2").performClick()
        // The topic selector also has a button in the pinned reading controls.
        if(ui.onAllNodesWithText("Edition start").fetchSemanticsNodes().isNotEmpty())ui.onNodeWithText("Edition start").performClick()
        ui.onNode(isSelectable() and hasText("Robotics")).performScrollTo().performClick()
        ui.onNodeWithText("Bookmark").performScrollTo().performClick()
        ui.onNodeWithText("Save to journal").performScrollTo().performClick()
        Assert.assertEquals(story.getString("title")+"\n"+story.getString("url"),b.get("note",day,id))
        Assert.assertEquals(1,b.rows("bookmark").count {it.item==id})
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithText("Mannesmann swim check").performScrollTo().performClick()
        ui.onNodeWithText("Waves, gap flow, flags and exit").performScrollTo().performTextReplacement("Observed posted flag at the exit.")
        ui.onNodeWithText("Save observation").performScrollTo().performClick()
        ui.waitUntil(10000){b.rows("observation",day).any { it.body.contains("Observed posted flag") }}
        Assert.assertTrue(b.markdown(day).contains("Observed posted flag"))
    }

    @Test fun malformedEventDeadlineCannotCreateAnAlarm(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).toString()
        val e=JSONObject().put("title","Test event").put("url","https://example.org/fixture-event")
            .put("mode","Remote").put("eligibility","Reviewed test entry").put("deadline","2026-02-30").put("time","25:68")
        val report=JSONObject().put("kind","hacks").put("title","Hackathon digest").put("summary","One fixture")
            .put("events",org.json.JSONArray().put(e))
        val row=Page("report",day,"hacks",report.toString())
        b.edit(listOf(row))
        try {
            ui.onNodeWithText("Hackathon digest").performScrollTo().performClick()
            ui.onNodeWithText("Application deadline unverified").assertExists()
            ui.onNodeWithText("Add deadline to Schedule").assertDoesNotExist()
        } finally { b.remove(row);b.flush() }
    }

    @Test fun rapidOfflineEditsStayOnTheirDate(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val first=today(b.prefs()).minusDays(20).toString()
        val second=today(b.prefs()).minusDays(19).toString()
        repeat(120){n->
            b.put("draft",first,"study","Argument A "+n)
            b.put("draft",second,"study","Argument B "+n)
        }
        b.flush()
        val persisted=b.db.pages().all().filter { it.shelf=="draft" && it.item=="study" }
        Assert.assertEquals("Argument A 119",persisted.single{it.day==first}.body)
        Assert.assertEquals("Argument B 119",persisted.single{it.day==second}.body)
    }

    @Test fun realServerRecoversPendingChanges(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val args=androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val token=requireNotNull(args.getString("apiToken"))
        val day=today(b.prefs()).toString()
        b.settings { p->
            val sources=p.getJSONObject("sources")
            sources.namesList().forEach { sources.put(it,false) }
            p.getJSONObject("schedule").getJSONObject("tech").put("time","08:17")
        }
        b.connection.edit().putString("url","http://127.0.0.1:18731").putString("key","wrong-credential").commit()
        try {
            val rejected=runCatching { Api.sync(b,day) }.exceptionOrNull()
            Assert.assertTrue("Expected an explicit authentication failure: "+rejected,rejected?.message?.contains("401")==true)
            Assert.assertTrue(b.get("meta","","pending").isNotEmpty())
            b.connection.edit().putString("key",token).commit()
            Api.sync(b,day,"tech")
            Api.sync(b,day,"tech")
            Assert.assertEquals("",b.get("meta","","pending"))
            Assert.assertEquals(1,b.rows("report",day).count { it.item=="tech" })
            val report=b.reports(day).single { it.getString("kind")=="tech" }
            Assert.assertFalse(report.getBoolean("demo"))
            Assert.assertEquals("08:17",report.getString("time"))
            Assert.assertEquals(day,report.getString("day"))
            b.connection.edit().remove("url").remove("key").commit()
            Assert.assertTrue(b.reports(day).any { it.getString("kind")=="tech" && !it.getBoolean("demo") })
        } finally { b.connection.edit().remove("url").remove("key").commit() }
    }

    @Test fun deadlineConversionHandlesMidnightAndPartialDates(){
        val zone=ZoneId.of("Africa/Casablanca")
        val event=JSONObject().put("deadlineAt","2026-11-26T23:30:00Z")
        val deadline=requireNotNull(eventDeadline(event,zone))
        Assert.assertEquals(LocalDate.of(2026,11,26),deadline.day)
        Assert.assertEquals(LocalTime.of(23,30),deadline.time)
        val before=eventDeadline(JSONObject().put("deadlineAt","2026-09-19T23:30:00Z"),zone)
        val after=eventDeadline(JSONObject().put("deadlineAt","2026-09-20T23:30:00Z"),zone)
        Assert.assertEquals(EventDeadline(LocalDate.of(2026,9,20),LocalTime.of(0,30)),before)
        Assert.assertEquals(EventDeadline(LocalDate.of(2026,9,20),LocalTime.of(23,30)),after)
        val winter=eventDeadline(JSONObject().put("deadlineAt","2026-02-26T23:30:00Z"),zone)
        Assert.assertEquals(EventDeadline(LocalDate.of(2026,2,26),LocalTime.of(23,30)),winter)
        Assert.assertNull(eventDeadline(event.put("deadlineAt","unconfirmed"),zone))
        event.remove("deadlineAt")
        event.put("deadline","2026-11-27")
        Assert.assertNull(requireNotNull(eventDeadline(event,zone)).time)
        Assert.assertNull(eventDeadline(event.put("deadline","2026-02-30"),zone))
    }

    @Test fun badLegacyReminderLeavesAgendaAndOtherAlarmsAvailable(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).toString()
        val old=Page("reminder",day,"qa-bad-time",JSONObject().put("title","Old reminder").put("time","25:68").toString())
        val valid=Page("reminder",day,"qa-good-time",JSONObject().put("title","Valid reminder").put("time","21:30").toString())
        b.edit(listOf(old,valid))
        try {
            ui.onNodeWithText("Old reminder").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Personal reminder · time unverified").assertExists()
            val ids=activities(b).map { it.id }
            Assert.assertTrue(valid.item in ids)
            Assert.assertFalse(old.item in ids)
        } finally {b.edit(removals=listOf(old,valid));b.flush()}
    }

    @Test fun pausingFromScheduleUpdatesToday(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val original=b.prefs().getJSONObject("schedule").getJSONObject("swim").getBoolean("enabled")
        try {
            ui.onNodeWithTag("nav-1").performClick()
            ui.onNodeWithText("Mannesmann swim check").performScrollTo().performClick()
            ui.onNodeWithText("Enabled").performScrollTo().performClick()
            ui.waitUntil(5000){b.prefs().getJSONObject("schedule").getJSONObject("swim").getBoolean("enabled")!=original}
            ui.onNodeWithTag("nav-0").performClick()
            if(original)ui.onNodeWithText("Mannesmann swim check").assertDoesNotExist()
            else ui.onNodeWithText("Mannesmann swim check").assertExists()
        } finally {
            b.settings { it.getJSONObject("schedule").getJSONObject("swim").put("enabled",original) };b.flush()
        }
    }
}

