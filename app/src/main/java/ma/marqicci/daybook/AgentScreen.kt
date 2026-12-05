package ma.marqicci.daybook

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.CalendarContract
import android.provider.AlarmClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import org.threeten.bp.LocalDate
import org.threeten.bp.ZoneOffset

internal fun calendarDraft(day: LocalDate, title: String, notes: String): Intent {
    val start = day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    return Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + 86_400_000L)
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
        .putExtra(CalendarContract.Events.TITLE, title.take(100))
        .putExtra(CalendarContract.Events.DESCRIPTION, notes)
}

@Composable internal fun AgentScreen(b: Book, day: LocalDate, back: () -> Unit) {
    val pages = LocalPages.current
    val date = day.toString()
    val records = remember(pages, date) {
        pages.filter { it.shelf == "agent" && it.day == date }.map { it.item to JSONObject(it.body) }
            .sortedByDescending { it.second.getLong("started") }
    }
    val active by b.agents.active.collectAsState()
    val small by b.phoneModel.status.collectAsState()
    val modelKey = b.get("meta", "", "agentModel", if (small.ready) "small" else "qwen")
    val model = if (modelKey == "small") b.phoneModel else b.largerModel
    val status by model.status.collectAsState()
    var goal by rememberSaveable(date) { mutableStateOf("") }
    var connections by rememberSaveable { mutableStateOf(false) }
    var setup by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf(false) }
    var feeds by rememberSaveable { mutableStateOf(false) }
    var apps by rememberSaveable { mutableStateOf(true) }
    var appearance by rememberSaveable { mutableStateOf(true) }
    var selected by rememberSaveable(date) { mutableStateOf<String?>(null) }
    val current = records.find { it.first == selected } ?: records.firstOrNull()
    val connected = !b.connection.getString("url", "").isNullOrBlank()
    Screen {
        Action("← Workflows", back)
        PageTitle("Run a goal")
        Field("What do you want to accomplish?", goal, { goal = it.take(560) }, false)
        if (goal.toByteArray().size > 560) Caption("Shorten the goal to 560 UTF-8 bytes.")
        Action(model.weights.title + if (status.ready) " · Ready" else " · Set up") { setup = true }
        val online = listOfNotNull("web search".takeIf { search && connected }, "API feeds".takeIf { feeds && connected })
        Action(if (online.isEmpty()) "Tools · Offline" else "Tools · " + online.joinToString(", ")) { connections = true }
        Button(enabled = goal.isNotBlank() && goal.toByteArray().size <= 560 && status.ready && active == null, onClick = {
            selected = null
            b.agents.start(date, goal.trim(), model, AgentAccess(search && connected, feeds && connected, apps, appearance))
        }, modifier = Modifier.fillMaxWidth()) { Text("Run on phone") }
        if (active != null && records.none { it.first == active }) Caption("An agent run is active on another date.")
        current?.let { (id, run) ->
            key(id) { AgentResult(b, day, id, run, active == id) }
        }
        if (records.size > 1) {
            Heading("Runs on " + nice(day, "MMM d"))
            records.forEach { (id, run) -> Action(run.getString("goal").take(80)) { selected = id } }
        }
    }
    if (connections) Sheet("Tools for this run", { connections = false }) {
        if (connected) {
            Toggle("Web search", search) { search = it }
            if (search) Caption("A query derived from your goal goes through your server to Brave Search.")
            Toggle("Configured API feeds", feeds) { feeds = it }
        } else Caption("Connect your server in Schedule to enable web search and API feeds.")
        Toggle("Calendar, Clock and sharing", apps) { apps = it }
        Toggle("Appearance suggestions", appearance) { appearance = it }
        Heading("Appearance")
        Action("Theme · " + b.get("meta", "", "theme", "system")) {
            val values = listOf("system", "light", "dark")
            b.put("meta", "", "theme", values[(values.indexOf(b.get("meta", "", "theme", "system")) + 1) % values.size])
        }
        Toggle("Compact screen spacing", b.get("meta", "", "layout") == "compact") {
            b.put("meta", "", "layout", if (it) "compact" else "comfortable")
        }
    }
    if (setup) {
        var install by rememberSaveable { mutableStateOf(false) }
        if (install) ModelSetup(model) { install = false } else Sheet("Local model", { setup = false }) {
            for ((key, weights) in listOf("qwen" to PhoneWeights.QWEN, "small" to PhoneWeights.SMALL)) {
                Action(weights.title + " · " + weights.sizeMB + " MB" + if (modelKey == key) " · Selected" else "") {
                    b.put("meta", "", "agentModel", key)
                }
            }
            Button(onClick = { install = true }) { Text(if (status.ready) "View installed model" else "Install " + model.weights.title) }
        }
    }
}

@Composable private fun AgentResult(b: Book, day: LocalDate, id: String, run: JSONObject, running: Boolean) {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var feedback by rememberSaveable { mutableStateOf("") }
    val state = run.getString("state")
    val steps = run.arr("steps").objects()
    val answer = run.optString("answer")
    CardBox {
        Heading(run.getString("goal"))
        Caption(run.getString("model") + " · " + when (state) {
            "running" -> if (running) run.optString("progress", "Starting") else "Interrupted"
            "done" -> "Completed"
            "failed" -> "Failed"
            else -> "Stopped"
        })
        if (running) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Action("Stop run") { b.agents.stop(id) }
        }
        if (state == "failed") Body(run.getString("error"))
        if (answer.isNotEmpty()) Body(answer)
        if (steps.isNotEmpty()) Action(if (expanded) "Hide steps" else "Show steps (" + steps.size + ")") { expanded = !expanded }
        if (expanded) for (step in steps) {
            StatusLine(step.getString("label") + if (step.getBoolean("ok")) "" else " · Failed")
            Body(step.getString("text"))
            if (step.getString("id") == "search") step.getString("text").lineSequence()
                .filter { it.startsWith("https://") || it.startsWith("http://") }.forEach { Web("Open source", it) }
        }
        if (state == "done") for (step in steps.filter { it.getBoolean("ok") }) {
            val action = step.getString("id")
            val value = step.getString("text")
            when (action) {
                "theme", "layout" -> {
                    val allowed = if (action == "theme") listOf("system", "light", "dark") else listOf("compact", "comfortable")
                    if (value in allowed) Action("Apply $value $action") {
                        b.put("meta", "", action, value)
                        feedback = "Applied $value $action."
                    }
                }
                "share", "calendar" -> Action(if (action == "calendar") "Open calendar draft" else "Share answer…") {
                    val intent = if (action == "calendar") calendarDraft(day, run.getString("goal"), answer)
                    else Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, answer), null)
                    try {
                        context.startActivity(intent)
                        feedback = if (action == "calendar") "Calendar editor opened." else "Share chooser opened."
                    } catch (_: ActivityNotFoundException) { feedback = "No compatible app is installed." }
                    catch (_: SecurityException) { feedback = "Android blocked this app handoff." }
                }
                "timer" -> value.toIntOrNull()?.takeIf { it in 1..86400 }?.let { seconds ->
                    Action("Set timer · $seconds seconds") {
                        try {
                            context.startActivity(Intent(AlarmClock.ACTION_SET_TIMER)
                                .putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, false))
                            feedback = "Timer request sent to Clock."
                        } catch (_: ActivityNotFoundException) { feedback = "No compatible clock app is installed." }
                        catch (_: SecurityException) { feedback = "Android blocked the timer request." }
                    }
                }
            }
        }
        if (feedback.isNotBlank()) Caption(feedback)
    }
}
