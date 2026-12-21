package org.sumidoku.android.core.image.upscale

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** The action before entering the native initializer for Auto or explicitly requested FP16. */
internal enum class Fp16ProbeStart {
    ProbeFp16,
    UseFp32AfterCrash,
    UseFp32AfterRejection,
    UseFp32WithoutMarker,
}

/**
 * Crash-resistant FP16 capability detection for both Auto and forced FP16.
 *
 * A native SIGSEGV cannot reach the C++ "FP16 failed, retry FP32" branch. Persist PROBING before
 * native code runs; seeing that state on the next initialization means the previous call never
 * returned, so FP16 is quarantined and native is entered directly in FP32 mode. BLOCKED_CRASH stays
 * on disk for the same software/OS fingerprint instead of being consumed once.
 */
internal class Fp16AutoProbeGuard(
    private val stateFile: File,
    private val fingerprint: String,
) {
    private enum class State {
        PROBING,
        SUPPORTED,
        BLOCKED_CRASH,
        BLOCKED_REJECTION,
    }

    @Synchronized
    fun begin(): Fp16ProbeStart {
        if (!stateFile.exists()) return startProbe()
        val persisted = readState()
        if (persisted == null) {
            // A partial/corrupt marker is indistinguishable from an interrupted native probe.
            writeState(State.BLOCKED_CRASH)
            return Fp16ProbeStart.UseFp32AfterCrash
        }
        if (persisted.first != fingerprint) return startProbe()
        return when (persisted.second) {
            State.PROBING -> {
                writeState(State.BLOCKED_CRASH)
                Fp16ProbeStart.UseFp32AfterCrash
            }
            State.SUPPORTED -> startProbe()
            State.BLOCKED_CRASH -> Fp16ProbeStart.UseFp32AfterCrash
            State.BLOCKED_REJECTION -> Fp16ProbeStart.UseFp32AfterRejection
        }
    }

    /** Completes a native FP16/Auto call that actually returned to Kotlin. */
    @Synchronized
    fun complete(initialized: Boolean, isFp16: Boolean) {
        if (!initialized) {
            // A normal Java/C++ return is not a crash loop. Permit a later retry because both the
            // FP16 path and its possible native FP32 fallback may have failed for a transient reason.
            stateFile.delete()
            return
        }
        writeState(if (isFp16) State.SUPPORTED else State.BLOCKED_REJECTION)
    }

    private fun startProbe(): Fp16ProbeStart =
        if (writeState(State.PROBING)) {
            Fp16ProbeStart.ProbeFp16
        } else {
            // Entering FP16 without a durable marker could create an unrecoverable crash loop.
            Fp16ProbeStart.UseFp32WithoutMarker
        }

    private fun readState(): Pair<String, State>? = runCatching {
        val lines = stateFile.readLines()
        require(lines.size == 2)
        Pair(lines[0], State.valueOf(lines[1]))
    }.getOrNull()

    private fun writeState(state: State): Boolean = runCatching {
        stateFile.parentFile?.let {
            if (!it.exists() && !it.mkdirs()) throw IOException("cannot create ${it.path}")
        }
        // Sync before native code runs: PROBING must survive an immediate process death. A torn
        // later write is handled conservatively by readState().
        FileOutputStream(stateFile, false).use { output ->
            output.write((fingerprint + "\n" + state.name + "\n").toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }.isSuccess
}
