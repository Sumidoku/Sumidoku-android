package org.sumidoku.android.core.image.upscale

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Fp16AutoProbeGuardTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val stateFile: File
        get() = File(temporaryFolder.root, "upscale/fp16-probe")

    private fun guard(fingerprint: String = "app-1(1);abi-1;os-1") =
        Fp16AutoProbeGuard(stateFile, fingerprint)

    @Test
    fun `an interrupted probe quarantines fp16 across process restarts`() {
        assertEquals(Fp16ProbeStart.ProbeFp16, guard().begin())

        // No complete(): this is the on-disk state left by a native SIGSEGV.
        assertEquals(Fp16ProbeStart.UseFp32AfterCrash, guard().begin())
        assertEquals(Fp16ProbeStart.UseFp32AfterCrash, guard().begin())
    }

    @Test
    fun `a successful fp16 probe may be validated again on the next initialization`() {
        val first = guard()
        assertEquals(Fp16ProbeStart.ProbeFp16, first.begin())
        first.complete(initialized = true, isFp16 = true)

        assertEquals(Fp16ProbeStart.ProbeFp16, guard().begin())
    }

    @Test
    fun `a normal native fp32 fallback is remembered without retrying fp16`() {
        val first = guard()
        assertEquals(Fp16ProbeStart.ProbeFp16, first.begin())
        first.complete(initialized = true, isFp16 = false)

        assertEquals(Fp16ProbeStart.UseFp32AfterRejection, guard().begin())
    }

    @Test
    fun `a native initialization failure that returned normally can be retried`() {
        val first = guard()
        assertEquals(Fp16ProbeStart.ProbeFp16, first.begin())
        first.complete(initialized = false, isFp16 = false)

        assertEquals(Fp16ProbeStart.ProbeFp16, guard().begin())
    }

    @Test
    fun `an app abi or os update gets one fresh probe after a crash`() {
        assertEquals(Fp16ProbeStart.ProbeFp16, guard(fingerprint = "app-1;abi-1;os-1").begin())

        assertEquals(Fp16ProbeStart.ProbeFp16, guard(fingerprint = "app-2;abi-1;os-1").begin())
        assertEquals(Fp16ProbeStart.ProbeFp16, guard(fingerprint = "app-2;abi-2;os-1").begin())
        assertEquals(Fp16ProbeStart.ProbeFp16, guard(fingerprint = "app-2;abi-2;os-2").begin())
    }

    @Test
    fun `a corrupt marker fails safe instead of retrying fp16`() {
        stateFile.parentFile?.mkdirs()
        stateFile.writeText("partial")

        assertEquals(Fp16ProbeStart.UseFp32AfterCrash, guard().begin())
        assertEquals(Fp16ProbeStart.UseFp32AfterCrash, guard().begin())
    }

    @Test
    fun `fp16 is not attempted when the probe marker cannot be persisted`() {
        val parentThatIsAFile = temporaryFolder.newFile("not-a-directory")
        val guard = Fp16AutoProbeGuard(File(parentThatIsAFile, "state"), "app-1;os-1")

        assertEquals(Fp16ProbeStart.UseFp32WithoutMarker, guard.begin())
    }
}
