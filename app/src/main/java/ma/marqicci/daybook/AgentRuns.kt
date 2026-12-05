package ma.marqicci.daybook

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentAccess(val search: Boolean, val feeds: Boolean, val apps: Boolean, val theme: Boolean)

class AgentRuns(private val book: Book) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    val active = MutableStateFlow<String?>(null)

    // All transitions and Book updates are serialized on the main thread.
    internal fun start(day: String, goal: String, model: PhoneModel, access: AgentAccess) {
        if (active.value != null || goal.isBlank() || !model.status.value.ready) return
        val id = uid()
        val steps = JSONArray()
        val snapshot = JSONObject().put("goal", goal).put("model", model.weights.title)
            .put("started", System.currentTimeMillis()).put("steps", steps).put("state", "running")
        fun save() = book.put("agent", day, id, snapshot.toString())
        active.value = id
        save()
        job = scope.launch {
            try {
                val tools = linkedMapOf<String, String>()
                if (access.search || access.feeds) {
                    snapshot.put("progress", "Connecting to tools")
                    save()
                    val catalog = withContext(Dispatchers.IO) { Api.agentTools(book) }
                    if (access.search && catalog.optBoolean("search")) tools["search"] = "Search the web"
                    if (access.feeds) for (feed in catalog.arr("feeds").objects().take(8)) {
                        val key = feed.getString("id")
                        if (key.matches(Regex("[a-z][a-z0-9_-]{0,23}"))) tools["feed_$key"] = feed.getString("label").take(60)
                    }
                    if (access.search && "search" !in tools) error("Web search is unavailable. Configure BRAVE_SEARCH_API_KEY on the server or turn off web search.")
                    if (access.feeds && tools.keys.none { it.startsWith("feed_") }) error("No API feeds are configured. Add AGENT_FEEDS on the server or turn off API feeds.")
                }
                if (access.apps) {
                    tools["share"] = "Prepare to share the result with another app"
                    tools["calendar"] = "Prepare a calendar event"
                    if (timerSeconds(goal) != null) tools["timer"] = "Set the requested timer in Clock"
                }
                if (access.theme) {
                    tools["theme"] = "Change the app display theme"
                    tools["layout"] = "Change screen spacing"
                }
                val runtime = object : AgentRuntime {
                    override suspend fun choose(instruction: String, input: String, options: List<String>) = model.choose(instruction, input, options)
                    override suspend fun write(instruction: String, input: String, limit: Int) = model.generate(instruction, input, limit)
                    override suspend fun read(id: String, query: String) = withContext(Dispatchers.IO) {
                        when {
                            id == "search" && access.search -> {
                                val sources = Api.agentSearch(book, query).arr("sources").objects()
                                if (sources.isEmpty()) "No search results." else sources.joinToString("\n\n") {
                                    it.getString("title") + "\n" + it.getString("excerpt") + "\n" + it.getString("url")
                                }
                            }
                            id.startsWith("feed_") && access.feeds && id in tools -> {
                                val feed = Api.agentFeed(book, id.removePrefix("feed_"))
                                feed.getString("text") + if (feed.optBoolean("truncated")) "\n[Excerpt]" else ""
                            }
                            else -> error("Unknown connection.")
                        }
                    }
                }
                val answer = runAgents(goal, tools, runtime, progress = { message ->
                    snapshot.put("progress", message)
                    save()
                }, record = { step ->
                    steps.put(JSONObject().put("id", step.id).put("label", step.label).put("text", step.text).put("ok", step.ok))
                    save()
                })
                ensureActive()
                snapshot.put("state", "done").put("answer", answer)
            } catch (e: CancellationException) {
                snapshot.put("state", "stopped")
                throw e
            } catch (e: Exception) {
                snapshot.put("state", "failed").put("error", e.message ?: "Run failed.")
            } finally {
                save()
                active.value = null
            }
        }
    }

    fun stop(id: String) { if (active.value == id) job?.cancel() }
}
