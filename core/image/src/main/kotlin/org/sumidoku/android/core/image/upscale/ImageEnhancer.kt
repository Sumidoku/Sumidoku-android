package org.sumidoku.android.core.image.upscale

import android.util.Log
import java.util.PriorityQueue
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Priority queue for waifu2x enhancement tasks, after mihon's ImageEnhancer:
 *
 * - visible pages win; adjacent and preload work otherwise alternate so background pages cannot
 *   starve, with smaller distance to the target page then FIFO inside each class;
 * - duplicate keys share one queued task, and a more urgent request boosts a queued or running one;
 * - [nextGeneration] drops every queued task of the previous reading session (chapter switch /
 *   leaving the reader), aborts native work at the next tile boundary and discards its late result;
 * - circuit breaker: [MAX_CONSECUTIVE_FAILURES] failures in a row (e.g. a broken Vulkan driver)
 *   disable enhancement until the next generation instead of stalling page loads.
 *
 * One worker and one ncnn Net: the GPU has a single compute queue anyway, and a second worker would
 * only interleave multi-second pages and double the peak bitmap footprint.
 */
@Singleton
class ImageEnhancer @Inject constructor() {

    companion object {
        private const val TAG = "Sumidoku/Upscale"

        const val PRIORITY_PRELOAD = 0
        const val PRIORITY_ELEVATED = 1
        const val PRIORITY_ADJACENT = 2
        const val PRIORITY_VISIBLE = 3

        private const val MAX_CONSECUTIVE_FAILURES = 3

        /**
         * A page this slow shrinks future preload windows to one page and trims the existing
         * background backlog. It must not disable preprocessing altogether: on a slow device the
         * next page is exactly where useful look-ahead is still needed.
         */
        private const val SLOW_TASK_MILLIS = 5_000L

        /** A later quick page proves the slow run was an outlier, so background work may resume. */
        private const val FAST_RECOVERY_MILLIS = 1_500L
    }

    private class Task(
        val key: String,
        var priority: Int,
        val distance: Int,
        val seq: Long,
        val generation: Int,
        val deferred: CompletableDeferred<Any?>,
        val block: suspend () -> Any?,
    ) {
        var started: Boolean = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val comparator = compareByDescending<Task> { it.priority }
        .thenBy { it.distance }
        .thenBy { it.seq }
    private val queue = PriorityQueue(comparator)
    private val taskByKey = HashMap<String, Task>()
    private val lock = ReentrantLock()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    private val _readyKeys = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Enhancement-cache keys that finished since the reader opened. The reader watches this to swap
     * a page from the already-shown source bitmap to the enhanced result instead of blocking the
     * first frame on a multi-second native run.
     */
    val readyKeys: StateFlow<Set<String>> = _readyKeys.asStateFlow()

    private val _processingKeys = MutableStateFlow<Set<String>>(emptySet())

    /** Keys queued or currently inside the native engine (drives the reader's "2x" badge). */
    val processingKeys: StateFlow<Set<String>> = _processingKeys.asStateFlow()

    @Volatile
    private var generation = 0

    @Volatile
    private var consecutiveFailures = 0

    @Volatile
    var isDisabled: Boolean = false
        private set

    /** True after a slow page; the reader uses this to shrink, not disable, its preload window. */
    @Volatile
    var isSlow: Boolean = false
        private set

    /** All native work is parked between tiles while a page turn is active. */
    @Volatile
    private var interactionPaused = false

    /** Background work is parked while menus/panels own the interaction, and during page turns. */
    @Volatile
    private var backgroundPauseRequested = false
    private var runningTask: Task? = null
    private var lastPriority: Int? = null

    /** Compose reads this between settled-page events; the worker publishes changes under [lock]. */
    val isBackgroundPaused: Boolean get() = interactionPaused || backgroundPauseRequested

    private var nextSeq = 0L

    init {
        scope.launch { workerLoop() }
    }

    /**
     * Runs [block] through the queue and returns its result. Returns null when enhancement is
     * circuit-broken, when the task's generation was superseded while queued, or when [block] itself
     * failed — callers must always have a non-enhanced fallback ready.
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> submit(
        key: String,
        priority: Int,
        distance: Int = 0,
        block: suspend () -> T?,
    ): T? {
        if (isDisabled) return null
        val gen = generation
        val deferred: CompletableDeferred<Any?>
        lock.withLock {
            val existing = taskByKey[key]
            if (existing != null) {
                // Boost a queued task's position when a more urgent request arrives for the same
                // page. Also record the boost on an in-flight task: panel pausing is priority-aware,
                // so a background page that just became visible must be allowed to finish.
                if (priority > existing.priority) {
                    boostPriorityLocked(existing, priority)
                }
                deferred = existing.deferred
            } else {
                if (priority == PRIORITY_PRELOAD && !canAdmitPreloadLocked()) {
                    return null
                }
                deferred = CompletableDeferred()
                val task = Task(key, priority, distance.coerceAtLeast(0), nextSeq++, gen, deferred) { block() }
                taskByKey[key] = task
                queue.add(task)
                _processingKeys.update { it + key }
                signal.trySend(Unit)
            }
            // A foreground request cannot make progress while a menu has parked the current
            // background tile loop. Let that in-flight page drain; no new background page starts.
            if (priority > PRIORITY_PRELOAD) updateNativePauseLocked()
        }
        return deferred.await() as T?
    }

    private fun boostPriorityLocked(task: Task, priority: Int) {
        if (priority <= task.priority) return
        if (!task.started) queue.remove(task)
        task.priority = priority
        if (!task.started) {
            queue.add(task)
            signal.trySend(Unit)
        }
    }

    /**
     * Reuses an existing queued/running task while restoring a page to the active window. Returns
     * true without another source decode; the caller only needs to issue a new Coil request on false.
     */
    fun boostIfScheduled(key: String, priority: Int): Boolean = lock.withLock {
        val task = taskByKey[key] ?: return@withLock false
        if (task.generation != generation) return@withLock false
        boostPriorityLocked(task, priority)
        if (priority > PRIORITY_PRELOAD) updateNativePauseLocked()
        true
    }

    /** Avoid a full-source decode when a preload is already scheduled or currently cannot run. */
    fun canPreload(key: String): Boolean = lock.withLock {
        val existing = taskByKey[key]
        if (existing != null) return@withLock false
        canAdmitPreloadLocked()
    }

    private fun canAdmitPreloadLocked(): Boolean {
        if (isDisabled || isBackgroundPaused) return false
        val preloadCount = taskByKey.values.count { it.priority == PRIORITY_PRELOAD }
        return EnhancementSchedulingPolicy.canAdmitPreload(preloadCount, taskByKey.size, isSlow)
    }

    /** Effective look-ahead for the current device speed; slow devices retain one page. */
    fun preloadAhead(configured: Int): Int =
        EnhancementSchedulingPolicy.preloadAhead(configured, isSlow)

    /** Park/resume all native tile submission during a page turn, and gate background queue work. */
    fun setPaused(paused: Boolean) {
        lock.withLock {
            if (interactionPaused == paused) return
            interactionPaused = paused
            updateNativePauseLocked()
            signal.trySend(Unit)
        }
    }

    /** Pause background work while chrome, menus or modal panels are being used. */
    fun setBackgroundPaused(paused: Boolean) {
        lock.withLock {
            if (backgroundPauseRequested == paused) return
            backgroundPauseRequested = paused
            updateNativePauseLocked()
            signal.trySend(Unit)
        }
    }

    private fun updateNativePauseLocked() {
        val running = runningTask
        val foregroundWaiting = running?.priority == PRIORITY_PRELOAD &&
            taskByKey.values.any { it !== running && it.priority > PRIORITY_PRELOAD }
        val pauseBackgroundTile = isBackgroundPaused && running?.priority == PRIORITY_PRELOAD &&
            !foregroundWaiting
        Waifu2xBridge.setPaused(interactionPaused || pauseBackgroundTile)
    }

    /**
     * Drops queued work that no longer belongs to the reader's visible/adjacent/preload window.
     * The running task is deliberately absent from [queue], so an off-window page already inside
     * native processing still finishes and reaches the cache. A later window update reissues its
     * request when the page becomes relevant again.
     */
    fun retainWindow(keys: Set<String>) {
        lock.withLock {
            val cancelled = queue.filter {
                EnhancementSchedulingPolicy.shouldCancelQueued(it.key, keys)
            }
            cancelled.forEach { task ->
                queue.remove(task)
                taskByKey.remove(task.key)
                _processingKeys.update { it - task.key }
                task.deferred.complete(null)
            }
            if (cancelled.isNotEmpty()) {
                Log.i(
                    EnhancementDecoder.APP_TAG,
                    "preload window: cancelled ${cancelled.size} queued off-window task(s), " +
                        "running task continues",
                )
            }
        }
    }

    /** Invalidates every queued task (chapter switch / leaving the reader) and re-arms the breaker. */
    fun nextGeneration() {
        lock.withLock {
            generation++
            // Also stop the page already inside nativeProcess; otherwise the queue is empty but the
            // GPU stays busy for the rest of that page.
            Waifu2xBridge.cancelInFlight()
            consecutiveFailures = 0
            isDisabled = false
            isSlow = false
            interactionPaused = false
            backgroundPauseRequested = false
            lastPriority = null
            updateNativePauseLocked()
            _readyKeys.value = emptySet()
            _processingKeys.value = emptySet()
            val iterator = queue.iterator()
            while (iterator.hasNext()) {
                val task = iterator.next()
                if (task.generation != generation) {
                    iterator.remove()
                    taskByKey.remove(task.key)
                    task.deferred.complete(null)
                }
            }
        }
    }

    /**
     * Fire-and-forget variant of [submit]: queues the work and returns immediately, so the caller
     * can show the source image and let [readyKeys] trigger the swap once the result is cached.
     */
    fun prefetch(key: String, priority: Int, distance: Int = 0, block: suspend () -> Any?) {
        scope.launch { submit(key, priority, distance, block) }
    }

    private fun pickNext(): Task? {
        lock.withLock {
            val stale = queue.filter { it.generation != generation }
            stale.forEach { task ->
                queue.remove(task)
                taskByKey.remove(task.key)
                _processingKeys.update { it - task.key }
                task.deferred.complete(null)
            }
            if (queue.isEmpty()) return null

            val pending = queue.toList()
            val foreground = pending.filter { it.priority > PRIORITY_PRELOAD }.minWithOrNull(comparator)
            val preload = pending.filter { it.priority == PRIORITY_PRELOAD }.minWithOrNull(comparator)
            val hasVisible = pending.any { it.priority >= PRIORITY_VISIBLE }
            val selectPreload = preload != null && EnhancementSchedulingPolicy.shouldSelectPreload(
                lastPriority = lastPriority,
                hasVisible = hasVisible,
                hasForeground = foreground != null,
                backgroundPaused = isBackgroundPaused,
            )
            val task = when {
                selectPreload -> preload
                foreground != null -> foreground
                !isBackgroundPaused -> preload
                else -> null
            } ?: return null

            queue.remove(task)
            task.started = true
            runningTask = task
            updateNativePauseLocked()
            return task
        }
    }

    private fun trimPreloadsForSlowDeviceLocked(): Int {
        val queuedPreloads = queue.filter { it.priority == PRIORITY_PRELOAD }.sortedWith(comparator)
        val excess = queuedPreloads.drop(EnhancementSchedulingPolicy.SLOW_MAX_PENDING_PRELOADS)
        excess.forEach { task ->
            queue.remove(task)
            taskByKey.remove(task.key)
            _processingKeys.update { it - task.key }
            task.deferred.complete(null)
        }
        return excess.size
    }

    private suspend fun workerLoop() {
        while (true) {
            val task = pickNext() ?: run {
                signal.receive()
                continue
            }
            val startedNs = System.nanoTime()
            val result = try {
                task.block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "enhancement failed: ${task.key}", e)
                null
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000
            lock.withLock {
                taskByKey.remove(task.key)
                if (runningTask === task) runningTask = null
                lastPriority = task.priority
                _processingKeys.update { it - task.key }
                if (task.generation != generation) {
                    // Superseded while running: the result belongs to the old reading session.
                    task.deferred.complete(null)
                } else {
                    if (result == null) {
                        consecutiveFailures++
                        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES && !isDisabled) {
                            isDisabled = true
                            Log.e(
                                TAG,
                                "circuit breaker: $MAX_CONSECUTIVE_FAILURES consecutive failures, " +
                                    "upscaling paused until the reader is reopened",
                            )
                        }
                    } else {
                        consecutiveFailures = 0
                        if (elapsedMs >= SLOW_TASK_MILLIS) {
                            val enteredSlowMode = !isSlow
                            isSlow = true
                            val dropped = trimPreloadsForSlowDeviceLocked()
                            if (enteredSlowMode) {
                                Log.i(
                                    TAG,
                                    "enhancement took ${elapsedMs}ms; preload window limited to one " +
                                        "page, dropped $dropped queued preload(s)",
                                )
                            }
                        } else if (elapsedMs <= FAST_RECOVERY_MILLIS) {
                            isSlow = false
                        }
                        // Keep every completed key for this reader generation. Trimming this set would
                        // make a still-visible page silently lose its ready flag (and stay on the
                        // source bitmap) once enough later pages finish. Generation changes clear it.
                        _readyKeys.update { it + task.key }
                    }
                    task.deferred.complete(result)
                }
                updateNativePauseLocked()
                signal.trySend(Unit)
            }
        }
    }
}
