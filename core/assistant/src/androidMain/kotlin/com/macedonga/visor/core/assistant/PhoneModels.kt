package com.macedonga.visor.core.assistant

import android.app.ActivityManager
import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.StatFs
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The models an Android phone runs by itself. Android's own download manager brings them, which goes on without Visor and
 * after a restart; each is checked against its known hash before it is used.
 */
class PhoneModels(private val context: Context) : OnPhone {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("phone_models", Context.MODE_PRIVATE)
    private val downloads = context.getSystemService(DownloadManager::class.java)
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private val folder: java.io.File? = context.getExternalFilesDir(FOLDER)

    override val models: List<PhoneModel> = if (folder != null && Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()) {
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        buildList {
            if (memory.totalMem >= MIN_MEMORY) add(GEMMA)
            // Advertised 12 GB handsets report less usable physical RAM. Admission is not a speed guarantee.
            if (memory.totalMem >= 10_500_000_000L) add(GEMMA_E4B)
        }
    } else emptyList()

    private fun file(model: PhoneModel) = File(folder, model.url.substringAfterLast('/'))
    private fun part(model: PhoneModel) = File(folder, file(model).name + ".part")

    private val _state = MutableStateFlow(
        models.associate { it.id to if (file(it).isFile) ModelState.Checking else ModelState.Absent },
    )
    override val state: StateFlow<Map<String, ModelState>> = _state.asStateFlow()

    private val _online = MutableStateFlow(networks.getNetworkCapabilities(networks.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
    override val online: StateFlow<Boolean> = _online.asStateFlow()
    override val metered: Boolean get() = networks.isActiveNetworkMetered

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    override val notes: Flow<String> = _notes.asSharedFlow()

    private val following = HashMap<String, Job>()
    private val checking = HashMap<String, Job>()
    private val engines = PhoneEngineSlot<LiteModel>(::open, { it.closeAfter() })

    /** Never trust a restored external file just because the byte count looks right. */
    @Synchronized
    private fun checkInstalled(model: PhoneModel) {
        checking.remove(model.id)?.cancel()
        checking[model.id] = scope.launch {
            val ok = try { verifiedCheckpoint(file(model), model.bytes, model.sha256) }
            catch (_: java.io.IOException) { false }
            val job = currentCoroutineContext()[Job]
            synchronized(this@PhoneModels) {
                if (isActive && checking[model.id] === job) {
                    val pending = prefs.getLong(DOWNLOAD + model.id, -1)
                    if (!ok) file(model).delete() // Also release a wrong-sized orphan for a new download.
                    when (restoredCheckpoint(ok, pending)) {
                        RestoreAction.KEEP_FINAL -> {
                            if (pending >= 0) {
                                // Android owns the .part destination, not the verified final name.
                                prefs.edit().remove(DOWNLOAD + model.id).apply()
                                downloads.remove(pending)
                            }
                            set(model, if (prefs.getInt(counter(CPU_TRIES, model.id), 0) >= TRIES) ModelState.Broken else ModelState.Ready)
                        }
                        RestoreAction.FOLLOW_DOWNLOAD -> follow(model)
                        RestoreAction.RETRY -> set(model, ModelState.Failed())
                    }
                    checking.remove(model.id)
                }
            }
        }
    }

    init {
        if (models.isNotEmpty()) networks.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            // Not whether Android could verify it: where its check is blocked, that says no on a network that works.
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                _online.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }

            override fun onLost(network: Network) {
                _online.value = false
            }
        })
        models.forEach { model ->
            if (_state.value[model.id] == ModelState.Checking) checkInstalled(model)
            else if (prefs.contains(DOWNLOAD + model.id)) follow(model)
        }
    }

    private fun set(model: PhoneModel, now: ModelState) = _state.update { it + (model.id to now) }

    override fun lacks(model: PhoneModel): Long =
        (model.bytes + SPARE_BYTES - part(model).length() - StatFs(checkNotNull(folder).path).availableBytes).coerceAtLeast(0)

    @Synchronized
    override fun get(model: PhoneModel, anyNetwork: Boolean) {
        require(models.any { it === model })
        if (state.value[model.id] == ModelState.Checking) return
        if (state.value[model.id] in setOf(ModelState.Ready, ModelState.Broken) && file(model).length() == model.bytes) {
            // It is here and did not start: the person has it try again.
            prefs.edit().remove(counter(GPU_TRIES, model.id)).remove(counter(CPU_TRIES, model.id)).apply()
            set(model, ModelState.Ready)
            return warm(model.id)
        }
        remove(model)
        val request = DownloadManager.Request(Uri.parse(model.url))
            .setTitle(model.title)
            .setAllowedOverMetered(anyNetwork).setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, FOLDER, part(model).name)
        val id = try {
            downloads.enqueue(request)
        } catch (_: IllegalArgumentException) {
            // The person has turned the phone's download manager off.
            return set(model, ModelState.Failed())
        }
        prefs.edit().putLong(DOWNLOAD + model.id, id).apply()
        set(model, ModelState.Coming(0))
        follow(model)
    }

    @Synchronized
    override fun remove(model: PhoneModel) {
        require(models.any { it === model })
        checking.remove(model.id)?.cancel()
        following.remove(model.id)?.cancel()
        prefs.getLong(DOWNLOAD + model.id, -1).takeIf { it >= 0 }?.let { downloads.remove(it) }
        prefs.edit().remove(DOWNLOAD + model.id).remove(counter(GPU_TRIES, model.id)).remove(counter(CPU_TRIES, model.id)).apply()
        set(model, ModelState.Absent)
        scope.launch { engines.remove(model.id) }
        file(model).delete()
        part(model).delete()
    }


    @Synchronized
    private fun follow(model: PhoneModel) {
        val id = prefs.getLong(DOWNLOAD + model.id, -1)
        following[model.id] = scope.launch {
            while (isActive) {
                val now = look(id)
                val whole = if (now == ModelState.Checking) {
                    synchronized(this@PhoneModels) {
                        if (prefs.getLong(DOWNLOAD + model.id, -1) != id) return@launch
                        set(model, now)
                    }
                    try { verifiedCheckpoint(part(model), model.bytes, model.sha256) }
                    catch (_: java.io.IOException) { false }
                } else false
                synchronized(this@PhoneModels) {
                    if (!isActive || prefs.getLong(DOWNLOAD + model.id, -1) != id) return@launch
                    if (now == ModelState.Checking) {
                        val kept = whole && part(model).renameTo(file(model))
                        if (!kept) part(model).delete()
                        if (!kept) _notes.tryEmit("${model.title} did not pass the model file check")
                        set(model, if (kept) ModelState.Ready else ModelState.Failed())
                    } else set(model, now)
                    if (now !is ModelState.Coming) {
                        prefs.edit().remove(DOWNLOAD + model.id).apply()
                        downloads.remove(id)
                        following.remove(model.id)
                        return@launch
                    }
                }
                delay(LOOK_MS)
            }
        }
    }

    /** How the download [id] goes; [ModelState.Checking] once all of it is here. */
    private fun look(id: Long): ModelState = downloads.query(DownloadManager.Query().setFilterById(id)).use { row ->
        // Cancelled from its notification.
        if (row == null || !row.moveToFirst()) return ModelState.Absent
        fun number(column: String) = row.getLong(row.getColumnIndexOrThrow(column))
        val done = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0)
        val why = number(DownloadManager.COLUMN_REASON).toInt()
        when (number(DownloadManager.COLUMN_STATUS).toInt()) {
            DownloadManager.STATUS_SUCCESSFUL -> ModelState.Checking
            DownloadManager.STATUS_FAILED -> ModelState.Failed(noSpace = why == DownloadManager.ERROR_INSUFFICIENT_SPACE)
            DownloadManager.STATUS_PAUSED -> ModelState.Coming(done, forWifi = why == DownloadManager.PAUSED_QUEUED_FOR_WIFI, stalled = why != DownloadManager.PAUSED_QUEUED_FOR_WIFI)
            else -> ModelState.Coming(done)
        }
    }

    // --- running -------------------------------------------------------------

    private var warming: Job? = null

    override suspend fun selectionChanged(keep: String?) {
        synchronized(this) { warming?.cancel(); warming = null }
        engines.keepOnly(keep)
    }

    @Synchronized override fun warm(id: String) {
        warming?.cancel()
        if (state.value[id] == ModelState.Ready) warming = scope.launch {
            try { engines.use(id) { } } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Loading status is reported by open(). No cloud fallback. */ }
            finally { restSoon() }
        }
    }

    override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject {
        check(state.value[id] == ModelState.Ready) { "Selected on-phone model is not ready" }
        return try {
            engines.use(id) {
                check(state.value[id] == ModelState.Ready) { "Selected on-phone model was removed" }
                it.respond(body, heard)
            }
        } finally { restSoon() }
    }

    private var rest: Job? = null
    @Synchronized private fun restSoon() {
        val token = engines.lastUse
        rest?.cancel()
        rest = scope.launch {
            delay(REST_AFTER)
            engines.releaseIfIdle(token)
        }
    }

    // Preserve driver-crash protection across upgrades for E2B, without poisoning another checkpoint.
    private fun counter(kind: String, id: String) = if (id == GEMMA.id) kind else "${kind}_$id"

    private suspend fun open(id: String): LiteModel {
        currentCoroutineContext().ensureActive()
        val model = models.first { it.id == id }
        check(state.value[id] == ModelState.Ready) { "Selected on-phone model is not verified" }
        val path = file(model).path
        val cache = File(context.cacheDir, "$FOLDER/$id").apply { mkdirs() }.path
        // A driver can take the whole app down with it: a start is counted before it is tried, and one that ends clears it.
        for ((gpu, tries) in listOf(true to GPU_TRIES, false to CPU_TRIES)) {
            val counter = counter(tries, id)
            val before = prefs.getInt(counter, 0)
            if (before >= TRIES) continue
            currentCoroutineContext().ensureActive()
            prefs.edit().putInt(counter, before + 1).commit()
            val chip = if (gpu) "graphics chip" else "processor"
            val began = System.nanoTime()
            val started = try {
                tryPhoneBackend { LiteModel(path, cache, gpu) }
            } catch (e: CancellationException) {
                // A cleanly returned cancellation is not a driver process death.
                prefs.edit().putInt(counter, before).commit()
                throw e
            }
            if (started != null) {
                prefs.edit().putInt(counter, 0).commit()
                _notes.tryEmit("${model.title} started on the $chip in ${(System.nanoTime() - began) / 1_000_000} ms")
                return started
            }
            _notes.tryEmit("${model.title} could not start on the $chip")
            prefs.edit().putInt(counter, TRIES).commit()
        }
        set(model, ModelState.Broken)
        error("${model.title} does not start on this phone")
    }

    private companion object {
        const val FOLDER = "models"
        const val DOWNLOAD = "download_"
        const val GPU_TRIES = "gpu_tries"
        const val CPU_TRIES = "cpu_tries"
        const val TRIES = 2
        const val LOOK_MS = 1_000L
        const val SPARE_BYTES = 500_000_000L
        val REST_AFTER = 10.minutes

        // A phone sold with 8 GB says a good deal less.
        const val MIN_MEMORY = 6_800_000_000L

        val GEMMA = PhoneModel(
            "gemma-4-e2b", "Gemma 4 E2B", 2_481_831_936,
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm",
            "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
        )
        val GEMMA_E4B = PhoneModel(
            "gemma-4-e4b", "Gemma 4 E4B", 3_486_040_064L,
            "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/80a37bb066c198b9464c839124b8541c33d5463f/gemma-4-E4B-it.litertlm",
            "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
        )
    }
}
