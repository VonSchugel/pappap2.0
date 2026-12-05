package ma.marqicci.daybook

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*
import org.threeten.bp.LocalDate

private val stepPrefix = Regex("""^\s*(?:[-*•]|\d{1,2}[.)])\s+""")

fun readProposedSteps(output: String): List<String> {
    val lines = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val listed = lines.filter { stepPrefix.containsMatchIn(it) }
    val steps = (listed.ifEmpty { lines }).map { it.replaceFirst(stepPrefix, "").trim() }
    require(steps.size in 2..8 && steps.all { it.length in 2..100 } && steps.distinct().size == steps.size) {
        "The model did not return usable steps. Try a more specific goal or enter the steps yourself."
    }
    return steps
}

@Composable fun WorkflowStudio(b: Book, day: LocalDate, editor: String?, setEditor: (String?) -> Unit, close: () -> Unit, open: (String) -> Unit) {
    LocalPages.current
    val rules = b.prefs().getJSONObject("schedule")
    var setup by rememberSaveable { mutableStateOf(false) }
    val model = b.phoneModel
    val state by model.status.collectAsState()
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var lastSaved by rememberSaveable { mutableStateOf<String?>(null) }
    val sessions = b.rows("session", day.toString()).associate { it.item to ActivitySession.read(it.body) }
    fun titleFor(id: String) = sessions[id]?.title ?: rules.getJSONObject(id).getString("title")
    val workflows = (rules.namesList() + sessions.keys).distinct().filter { it.startsWith("activity-") }
        .sortedWith(compareBy<String> { it != lastSaved }.thenBy { when (sessions[it]?.complete) { false -> 0; null -> 1; true -> 2 } }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { titleFor(it) }.thenBy { it })
    var query by rememberSaveable { mutableStateOf("") }
    var templates by rememberSaveable { mutableStateOf(false) }
    val filter = if (workflows.size >= 5) query.trim() else ""
    val matching = workflows.filter { id ->
        val rule = rules.optJSONObject(id)
        val run = sessions[id]
        filter.isEmpty() || titleFor(id).contains(filter, true) || run?.prompts.orEmpty().any { it.contains(filter, true) } ||
            (rule != null && (rule.getString("title").contains(filter, true) || rule.arr("prompts").texts().any { it.contains(filter, true) }))
    }
    if (editor != null) {
        val key = editor
        val preset = if (key.startsWith("template/")) key.substringAfter('/') else null
        WorkflowEditor(b, key.takeIf { it.startsWith("activity-") }, preset, close = { setEditor(null) }) { saved ->
            query = ""
            lastSaved = saved
            setEditor(null)
            scope.launch { scroll.scrollTo(0) }
        }
        return
    }
    Screen(scroll) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Action("← Today", close)
            Action(when {
                state.ready -> "Model ready"
                state.copiedMB != null -> "Installing · ${state.copiedMB} MB"
                else -> "Phone model"
            }) { setup = true }
        }
        PageTitle("Workflows")
        Button(onClick = { setEditor("new") }, modifier = Modifier.fillMaxWidth()) {
            Mark(R.drawable.ic_plus, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Design a workflow")
        }
        OutlinedButton(onClick = { open("agent") }, modifier = Modifier.fillMaxWidth()) { Text("Run a goal with agents") }
        if (workflows.isNotEmpty()) {
            Heading("Your workflows")
            if (workflows.size >= 5) {
                Field("Search workflows", query, { query = it })
                if (filter.isNotEmpty()) Action("Clear search") { query = "" }
            }
            if (matching.isEmpty()) Body("No workflows match “$filter”.")
            matching.forEach { id ->
                val rule = rules.optJSONObject(id)
                val session = sessions[id]
                val title = titleFor(id)
                val steps = rule?.arr("prompts")?.texts().orEmpty()
                val statusLabel = when (session?.complete) { true -> "Completed"; false -> "In progress"; null -> "Ready to start" }
                val action = when (session?.complete) { true -> "View run"; false -> "Resume run"; null -> "Start run" }
                CardBox {
                    StatusLine(statusLabel, if (session?.complete == true) R.drawable.ic_check else R.drawable.ic_activity)
                    Heading(title)
                    Caption(when {
                        session != null -> if (session.scheduled) "Scheduled · " + session.time else "On demand"
                        rule != null && rule.optBoolean("enabled") -> describeDays(rule.weekdays()) + " · " + rule.getString("time")
                        else -> "On demand"
                    })
                    if (session != null) RunProgress(session) else if (steps.isNotEmpty()) {
                        Caption("${steps.size} ${if (steps.size == 1) "step" else "steps"} · " + steps.first())
                    }
                    Button(onClick = { if (b.startWorkflow(day, id)) open(id) }, modifier = Modifier.fillMaxWidth().testTag("run-$id")
                        .semantics { contentDescription = "$action for $title" }) { Text("$action · " + nice(day, "MMM d")) }
                    if (rule != null) {
                        val definitionTitle = rule.getString("title")
                        TextButton(onClick = { setEditor(id) }, modifier = Modifier.semantics { contentDescription = "Edit $definitionTitle" }) {
                            Text(if (definitionTitle == title) "Edit workflow" else "Edit workflow · $definitionTitle")
                        }
                    }
                }
            }
            OutlinedButton(onClick = { templates = !templates }) { Text(if (templates) "Hide templates" else "Browse templates") }
        }
        if (workflows.isEmpty() || templates) {
            Heading("Start from a template")
            for (name in listOf("Meeting", "Handover", "Study", "Project", "Writing", "Review")) {
                Surface(shape = RoundedCornerShape(14.dp), color = panel, border = androidx.compose.foundation.BorderStroke(1.dp, line)) {
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Use $name template") {
                        setEditor("template/$name")
                    }.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Mark(when (name) {
                            "Meeting", "Review" -> R.drawable.ic_brief
                            "Study", "Writing" -> R.drawable.ic_pencil
                            else -> R.drawable.ic_activity
                        }, tint = leaf)
                        Column(Modifier.weight(1f)) { Body(name); Caption(starters.getValue(name).last()) }
                        Mark(R.drawable.ic_chevron, Modifier.size(18.dp), leaf)
                    }
                }
            }
        }
    }
    if (setup) ModelSetup(model) { setup = false }

}

@Composable internal fun RunProgress(session: ActivitySession) {
    val count = session.answers.count { it.isNotBlank() }
    Caption("$count of ${session.prompts.size} steps filled")
    if (session.prompts.isNotEmpty()) LinearProgressIndicator(progress = { count.toFloat() / session.prompts.size },
        modifier = Modifier.fillMaxWidth())
}

@Composable internal fun ModelSetup(model: PhoneModel, close: () -> Unit) {
    val state by model.status.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.install(uri) }
    Sheet("Phone model", close) {
        Heading(model.weights.title)
        Body("The English instruction model drafts workflows and works through your steps on this phone. After setup you can use it in airplane mode.")
        when {
            !model.supported -> Caption("Model inference requires a 64-bit phone. You can create and run workflows manually here.")
            state.ready -> StatusLine("Verified file installed · ready offline")
            state.copiedMB != null -> {
                LinearProgressIndicator(progress = { (state.copiedMB!! / model.weights.sizeMB.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Caption("Installing · ${state.copiedMB} of ${model.weights.sizeMB} MB")
                Action("Cancel transfer") { model.cancelInstall() }
            }
            else -> {
                Caption("Allow ${model.weights.spaceMB} MB of free storage. Generation speed depends on the phone.")
                Button(onClick = { model.install() }) { Text("Download · ${model.weights.sizeMB} MB") }
                Action("Import matching GGUF file") { picker.launch(arrayOf("*/*")) }
            }
        }
        if (state.error.isNotEmpty()) Body(state.error)
        Web("Model details and license", model.weights.url.substringBefore("/resolve/"))
    }
}

@Composable fun WorkflowDesigner(model: PhoneModel, goal: String, onGoal: (String) -> Unit, apply: (String, List<String>) -> Unit) {
    var setup by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var preview by rememberSaveable { mutableStateOf("") }
    var previewGoal by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val status by model.status.collectAsState()
    Field("What should this workflow help you do?", goal, { input ->
        val next = input.take(500)
        if (next != goal) {
            job?.cancel()
            error = ""
            onGoal(next)
        }
    }, false)
    if (status.ready) {
        Button(enabled = goal.isNotBlank() && job == null, onClick = {
            val request = goal.trim()
            val task = scope.launch {
                try {
                    error = ""
                    val result = model.generate("Design a repeatable workflow. Return exactly three short numbered instructions, one per line. First collect the user's notes, then transform them, then produce a useful result. No introduction.", request, limit = 200, planning = true)
                    preview = readProposedSteps(result).joinToString("\n")
                    previewGoal = request
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    ensureActive()
                    error = e.message ?: "Could not draft the workflow."
                }
            }
            job = task
            task.invokeOnCompletion { if (job === task) job = null }
        }) { Text(if (job == null) "Propose steps" else "Drafting on phone…") }
        if (job != null) Action("Stop drafting") { job?.cancel() }
    } else Action("Set up model to propose steps") { setup = true }
    if (preview.isNotEmpty()) Sheet("Proposed workflow", { preview = "" }, "Discard") {
        preview.lines().forEachIndexed { i, value -> Body("${i + 1}. $value") }
        Button(onClick = {
            apply(previewGoal, preview.lines())
            preview = ""
        }) { Text("Use these steps") }
    }
    if (error.isNotBlank()) Caption(error)
    if (setup) ModelSetup(model) { setup = false }
}

suspend fun draftRemaining(session: ActivitySession, onStep: (Int) -> Unit, generate: suspend (String, String) -> String): ActivitySession {
    require(session.answers.size == session.prompts.size && !session.complete)
    require(session.answers.first().isNotBlank()) { "Enter your material in the first step." }
    val answers = session.answers.toMutableList()
    for (i in 1 until answers.size) {
        if (answers[i].isNotBlank()) continue
        onStep(i)
        val notes = (0 until i).joinToString("\n\n") { j -> session.prompts[j] + "\n" + answers[j] }
        val input = "Workflow: " + session.title + "\nEarlier steps:\n" + notes + "\nCurrent instruction: " + session.prompts[i]
        answers[i] = generate("Complete the current instruction using the earlier steps. Be concise. Preserve the supplied facts. Identify missing information when necessary.", input)
    }
    return session.copy(answers = answers)
}

@Composable fun RunAssistant(b: Book, session: ActivitySession, current: () -> ActivitySession, save: (ActivitySession) -> Unit) {
    var sourceRevision by rememberSaveable { mutableStateOf("") }
    var proposed by rememberSaveable { mutableStateOf<ArrayList<String?>?>(null) }
    var message by remember { mutableStateOf("") }
    var step by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    var setup by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val model = b.phoneModel
    val status by model.status.collectAsState()
    if (session.answers.drop(1).none { it.isBlank() } && proposed == null && job == null) return
    CardBox {
        Heading("Run with phone model")
        Caption("Enter source material in the first step. The model drafts the empty steps in order, using each result in the next step.")
        if (!status.ready) Action("Set up phone model") { setup = true }
        else if (job != null) {
            Caption("Drafting step ${step + 1} of ${session.prompts.size}…")
            Action("Stop generation") { job?.cancel() }
        } else Button(enabled = session.answers.first().isNotBlank() && proposed == null, onClick = {
            sourceRevision = identity(session.json())
            val task = scope.launch {
                try {
                    message = ""
                    val result = draftRemaining(session, { step = it }) { instruction, input -> model.generate(instruction, input) }
                    proposed = ArrayList(result.answers.mapIndexed { i, value -> value.takeIf { session.answers[i].isBlank() } })
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    ensureActive()
                    message = e.message ?: "Generation failed. Your notes are saved."
                }
            }
            job = task
            task.invokeOnCompletion { if (job === task) job = null }
        }) { Text("Draft remaining steps") }
        if (message.isNotBlank()) Caption(message)
    }
    if (setup) ModelSetup(model) { setup = false }
    proposed?.let { draft ->
        val valid = identity(session.json()) == sourceRevision
        var discardEdits by rememberSaveable { mutableStateOf(false) }
        var edited by rememberSaveable { mutableStateOf(false) }
        fun dismissReview() { if (edited) discardEdits = true else proposed = null }
        AlertDialog(onDismissRequest = ::dismissReview, title = { Heading("Review generated steps") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!valid) Body("This run changed. Discard these drafts and generate again from the latest notes.")
                    else draft.forEachIndexed { i, value ->
                        if (value != null) Field(session.prompts[i], value, { changed ->
                            edited = true
                            proposed = ArrayList(draft).apply { set(i, changed) }
                        }, false)
                    }
                }
            },
            confirmButton = {
                Button(enabled = valid, onClick = {
                    val latest = current()
                    if (identity(latest.json()) == sourceRevision) {
                        save(latest.copy(answers = latest.answers.mapIndexed { i, answer -> draft[i] ?: answer }))
                    } else message = "The run changed. Generate again using your latest notes."
                    proposed = null
                }) { Text("Apply to this run") }
            },
            dismissButton = { Action("Discard", ::dismissReview) })
        if (discardEdits) AlertDialog(onDismissRequest = { discardEdits = false },
            title = { Heading("Discard edited drafts?") }, text = { Body("Your changes to the proposed answers will be lost.") },
            confirmButton = { Action("Discard drafts") { proposed = null } },
            dismissButton = { Action("Keep editing") { discardEdits = false } })
    }
}
