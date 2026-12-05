package ma.marqicci.daybook

import android.content.Context
import android.net.Uri
import android.os.Process
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ma.marqicci.inference.LocalInference
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.net.ssl.HttpsURLConnection

private const val DOWNLOAD = "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/ddde4293f6050e8b81cca2ea2438c2fe444a0d5b/SmolLM2-360M-Instruct-Q4_K_M.gguf"
private const val MODEL_HASH = "2fa3f013dcdd7b99f9b237717fa0b12d75bbb89984cc1274be1471a465bac9c2"
enum class PhoneWeights(val title: String, val nameOnDisk: String, val url: String,
                       val sha256: String, val sizeMB: Int, val spaceMB: Int) {
    SMALL("SmolLM2 360M", "smollm2-360m-q4km.gguf", DOWNLOAD, MODEL_HASH, 271, 280),
    QWEN("Qwen2.5 1.5B", "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/dd26da440ef0330c47919d1ecae0966d24022222/qwen2.5-1.5b-instruct-q4_k_m.gguf",
        "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e", 1118, 1150);
}

data class ModelStatus(val ready: Boolean, val copiedMB: Int? = null, val error: String = "")

class PhoneModel(private val context: Context, ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
                 val weights: PhoneWeights = PhoneWeights.SMALL) {
    private val file = File(context.noBackupFilesDir, weights.nameOnDisk)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private companion object { val inference = Mutex() }
    private var transfer: Job? = null
    val supported = Process.is64Bit()
    val status = MutableStateFlow(ModelStatus(file.isFile))

    // Called on the main thread. The transfer survives a rotation or tab change.
    @Synchronized fun install(uri: Uri? = null) {
        if (!supported || status.value.ready || transfer != null) return
        status.value = ModelStatus(false, 0)
        var failure = ""
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val part = File(file.parentFile, file.name + ".part")
            var connection: HttpsURLConnection? = null
            try {
                part.delete()
                val maxBytes = weights.spaceMB * 1_000_000L
                check(file.parentFile!!.usableSpace >= maxBytes) { "Free at least ${weights.spaceMB} MB and try again." }
                val stream: InputStream = if (uri != null) {
                    requireNotNull(context.contentResolver.openInputStream(uri)) { "Could not open the selected file." }
                } else {
                    val http = URL(weights.url).openConnection() as HttpsURLConnection
                    connection = http
                    http.connectTimeout = 15000
                    http.readTimeout = 30000
                    check(http.responseCode in 200..299) { "The model host returned HTTP ${http.responseCode}. Retry or import the model file." }
                    http.inputStream
                }
                val hash = MessageDigest.getInstance("SHA-256")
                stream.use { input ->
                    part.outputStream().buffered().use { output ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= maxBytes) { "Choose the ${weights.title} Q4_K_M file." }
                            hash.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                            status.value = ModelStatus(false, (total / 1_000_000).toInt())
                        }
                    }
                }
                val digest = hash.digest().joinToString("") { "%02x".format(it) }
                check(digest == weights.sha256) { "File verification failed. Download again or choose the matching Q4_K_M file." }
                ensureActive()
                Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: "Model installation failed."
            } finally {
                connection?.disconnect()
                part.delete()
            }
        }
        transfer = job
        // Completion also runs when the job is cancelled before its first instruction.
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                transfer = null
                status.value = ModelStatus(file.isFile, error = if (cause is CancellationException) "" else failure)
            }
        }
        job.start()
    }
    @Synchronized fun cancelInstall() { transfer?.cancel() }

    suspend fun choose(instruction: String, input: String, options: List<String>): String {
        require(options.isNotEmpty() && options.all { it.matches(Regex("[a-z][a-z0-9_-]{0,32}")) })
        val grammar = "root ::= " + options.joinToString(" | ") { "\"" + it + "\"" }
        return infer(instruction, input, 40, false, grammar).also {
            check(it in options) { "The model returned an unavailable action." }
        }
    }

    suspend fun generate(instruction: String, input: String, limit: Int = 140, planning: Boolean = false): String =
        infer(instruction, input, limit, planning, "")

    private suspend fun infer(instruction: String, input: String, limit: Int, planning: Boolean, grammar: String): String = inference.withLock {
        check(supported && file.isFile) { "Install the phone model in Workflows first." }
        fun clean(s: String) = s.replace("<|", "< |")
        val prompt = "<|im_start|>system\n${clean(instruction)}<|im_end|>\n<|im_start|>user\n${clean(input)}<|im_end|>\n<|im_start|>assistant\n"
        val result = runInterruptible(Dispatchers.Default) {
            try {
                LocalInference.generate(file.absolutePath, prompt.toByteArray(), limit, planning, grammar).toString(Charsets.UTF_8).trim()
            } catch (e: LinkageError) { throw IllegalStateException("The inference runtime could not load on this device.", e) }
        }
        check(result.isNotEmpty()) { "The model returned an empty answer. Revise the instruction and retry." }
        result
    }
}
