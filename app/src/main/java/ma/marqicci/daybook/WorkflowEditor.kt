package ma.marqicci.daybook

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private data class EditorStep(val id: String = uid(), val text: String)

private val stepsSaver = listSaver<List<EditorStep>, String>(
    save = { steps -> steps.flatMap { listOf(it.id, it.text) } },
    restore = { values -> values.chunked(2).map { EditorStep(it[0], it[1]) } }
)

private fun workflowError(title: String, steps: List<String>, scheduled: Boolean, days: Set<Int>): String? {
    if (title.isBlank()) return "Enter a workflow name to save."
    val seen = mutableSetOf<String>()
    for ((index, text) in steps.withIndex()) {
        if (text.isBlank()) return "Write an instruction for step ${index + 1}."
        if (text.length > 100) return "Shorten step ${index + 1} to 100 characters."
        if (!seen.add(text)) return "Give step ${index + 1} a distinct instruction."
    }
    return if (scheduled && days.isEmpty()) "Choose a weekday or turn off the schedule." else null
}

@Composable internal fun WorkflowEditor(b: Book, id: String?, preset: String?, close: () -> Unit, onSaved: (String) -> Unit) {
    val original = remember(id) { id?.let { b.prefs().getJSONObject("schedule").optJSONObject(it) } }
    val initialTitle = original?.optString("title") ?: preset.orEmpty()
    val initialSteps = remember(id, preset) {
        original?.arr("prompts")?.texts()?.takeIf { it.isNotEmpty() }
            ?: starters[preset] ?: listOf("")
    }
    val initialRepeat = original?.optBoolean("enabled") ?: false
    val initialDays = original?.weekdays() ?: everyDay
    val initialTime = original?.optString("time") ?: "12:00"
    var title by rememberSaveable { mutableStateOf(initialTitle) }
    var steps by rememberSaveable(stateSaver = stepsSaver) {
        mutableStateOf(initialSteps.map { EditorStep(text = it) })
    }
    var scheduled by rememberSaveable { mutableStateOf(initialRepeat) }
    var dayNumbers by rememberSaveable { mutableStateOf(initialDays.sorted().toIntArray()) }
    var time by rememberSaveable { mutableStateOf(initialTime) }
    var showDesigner by rememberSaveable { mutableStateOf(false) }
    var goal by rememberSaveable { mutableStateOf("") }
    var discard by rememberSaveable { mutableStateOf(false) }
    val days = dayNumbers.toSet()
    val prompts = steps.map { it.text.trim() }
    val error = workflowError(title, prompts, scheduled, days)
    val dirty = title != initialTitle || steps.map { it.text } != initialSteps || scheduled != initialRepeat ||
        days != initialDays || time != initialTime || goal.isNotBlank()
    fun leave() { if (dirty) discard = true else close() }

    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = paper) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                val focus = LocalFocusManager.current
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Heading(if (id == null) "New workflow" else "Edit workflow") }
                    Action("Cancel", ::leave)
                }
                Rule()
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Field("Workflow name", title, { title = it.take(100) })
                    OutlinedButton(onClick = { showDesigner = !showDesigner }) {
                        Text(if (showDesigner) "Hide goal designer" else "Design from a goal")
                    }
                    if (showDesigner) WorkflowDesigner(b.phoneModel, goal, { goal = it }) { request, proposal ->
                        if (title.isBlank()) title = request.take(100)
                        steps = proposal.map { EditorStep(text = it) }
                        showDesigner = false
                        focus.clearFocus()
                    }
                    Heading("Steps")
                    Caption("Capture your input first. Each following step can use the answers above it.")
                    steps.forEachIndexed { index, step ->
                        key(step.id) {
                            var menu by remember { mutableStateOf(false) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) {
                                    Field("Step ${index + 1}", step.text, { value ->
                                        steps = steps.toMutableList().apply { set(index, step.copy(text = value)) }
                                    })
                                }
                                Box {
                                    IconAction(R.drawable.ic_more, "Options for step ${index + 1}") { menu = true }
                                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        fun move(to: Int) {
                                            menu = false
                                            steps = steps.toMutableList().apply { add(to, removeAt(index)) }
                                        }
                                        DropdownMenuItem(text = { Text("Move up") }, enabled = index > 0, onClick = { move(index - 1) })
                                        DropdownMenuItem(text = { Text("Move down") }, enabled = index < steps.lastIndex, onClick = { move(index + 1) })
                                        DropdownMenuItem(text = { Text("Remove step") }, enabled = steps.size > 1, onClick = {
                                            menu = false
                                            steps = steps.filterNot { it.id == step.id }
                                        })
                                    }
                                }
                            }
                        }
                    }
                    OutlinedButton(enabled = steps.size < 8, onClick = { steps = steps + EditorStep(text = "") }) {
                        Mark(R.drawable.ic_plus, Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Add step")
                    }
                    if (steps.size == 8) Caption("Maximum of 8 steps.")
                    Rule()
                    Toggle("Repeat on schedule", scheduled) { scheduled = it }
                    if (scheduled) {
                        ClockButton("Time", time) { time = it }
                        WeekdaySelector(days) { dayNumbers = it.sorted().toIntArray() }
                    } else Caption("Open this workflow whenever you need it.")
                }
                Rule()
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (error != null) Text(error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall, color = muted)
                    Button(enabled = error == null, modifier = Modifier.fillMaxWidth(), onClick = {
                        val key = b.saveActivityRule(id, title, time, days.ifEmpty { initialDays.ifEmpty { everyDay } }, prompts, scheduled)
                        focus.clearFocus()
                        onSaved(key)
                    }) { Text("Save workflow") }
                }
            }
        }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false },
        title = { Heading("Discard changes?") },
        text = { Body("Your edits to this workflow haven’t been saved.") },
        confirmButton = { Action("Discard changes", close) },
        dismissButton = { Action("Keep editing") { discard = false } })
}
