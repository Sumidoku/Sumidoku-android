package org.sumidoku.android.core.image.upscale

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device verification of model extraction, JNI, ncnn and both preprocessing paths.
 *
 * Run on an ARM device:
 * `./gradlew :core:image:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=org.sumidoku.android.core.image.upscale.Waifu2xInstrumentedTest`
 *
 * The preprocessing test writes source/result PNGs to the test app's external files directory for
 * visual inspection. GPU preprocessing may legitimately fall back to staged conversion after its
 * self-test; the log line records the path that actually ran. Unsupported ABIs skip these tests.
 */
@RunWith(AndroidJUnit4::class)
class Waifu2xInstrumentedTest {
    @Test
    fun preprocessingModesProduceNonDegenerate2xPages() = runBlocking {
        assumeTrue("waifu2x native library is unavailable on this ABI", Waifu2xBridge.available)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = makeTestPattern(300, 200)
        try {
            for (mode in UpscalePreprocessingMode.entries) {
                assertTrue(
                    "engine init failed for $mode: ${Waifu2xBridge.isReady}",
                    Waifu2xBridge.ensureInitialized(
                        context,
                        DenoiseLevel.LOW,
                        UpscalePrecision.AUTO,
                        mode,
                    ),
                )
                if (mode == UpscalePreprocessingMode.CPU) {
                    assertFalse("CPU preprocessing must not create fused pipelines", Waifu2xBridge.isFused)
                }
                val output = requireNotNull(Waifu2xBridge.process(input)) { "process failed for $mode" }
                assertEquals(input.width * Waifu2xBridge.SCALE, output.width)
                assertEquals(input.height * Waifu2xBridge.SCALE, output.height)
                assertEquals(Bitmap.Config.ARGB_8888, output.config)
                assertUsefulPixels(output)
                Log.i(
                    TAG,
                    "$mode: ${input.width}x${input.height} -> ${output.width}x${output.height}, " +
                        "vulkan=${Waifu2xBridge.isVulkan}, fp16=${Waifu2xBridge.isFp16}, " +
                        "fused=${Waifu2xBridge.isFused}",
                )
                val outDir = File(
                    context.getExternalFilesDir(null) ?: context.filesDir,
                    "waifu2x-smoke",
                ).apply { mkdirs() }
                if (mode == UpscalePreprocessingMode.CPU) savePng(input, File(outDir, "input.png"))
                savePng(output, File(outDir, "output-${mode.raw}.png"))
                output.recycle()
            }
        } finally {
            Waifu2xBridge.release()
            input.recycle()
        }
    }

    @Test
    fun allDenoiseModelsLoadAndRun() = runBlocking {
        assumeTrue("waifu2x native library is unavailable on this ABI", Waifu2xBridge.available)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = makeTestPattern(128, 96)
        try {
            for (model in DenoiseLevel.entries) {
                assertTrue(
                    "init failed for $model",
                    Waifu2xBridge.ensureInitialized(
                        context,
                        model,
                        UpscalePrecision.AUTO,
                        UpscalePreprocessingMode.CPU,
                    ),
                )
                val output = requireNotNull(Waifu2xBridge.process(input)) { "process failed for $model" }
                assertEquals(input.width * 2, output.width)
                assertEquals(input.height * 2, output.height)
                assertUsefulPixels(output)
                output.recycle()
            }
        } finally {
            Waifu2xBridge.release()
            input.recycle()
        }
    }

    private fun assertUsefulPixels(bitmap: Bitmap) {
        var min = 255
        var max = 0
        for (y in 0 until bitmap.height step 7) {
            for (x in 0 until bitmap.width step 7) {
                val pixel = bitmap.getPixel(x, y)
                assertEquals("output alpha must be opaque", 255, Color.alpha(pixel))
                val green = Color.green(pixel)
                min = minOf(min, green)
                max = maxOf(max, green)
            }
        }
        assertTrue("output is degenerate: green range=$min..$max", max - min >= 8)
    }

    private fun makeTestPattern(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.LTGRAY
        paint.strokeWidth = 1f
        val step = width / 10f
        var x = 0f
        while (x <= width) {
            canvas.drawLine(x, 0f, x, height.toFloat(), paint)
            x += step
        }
        var y = 0f
        while (y <= height) {
            canvas.drawLine(0f, y, width.toFloat(), y, paint)
            y += step
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(220, 40, 40)
        canvas.drawCircle(width * 0.3f, height * 0.4f, height * 0.2f, paint)
        paint.color = Color.rgb(40, 60, 200)
        canvas.drawRect(width * 0.55f, height * 0.25f, width * 0.85f, height * 0.6f, paint)
        paint.color = Color.BLACK
        canvas.drawRect(width * 0.1f, height * 0.75f, width * 0.9f, height * 0.8f, paint)
        return bitmap
    }

    private fun savePng(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val TAG = "Sumidoku/UpscaleTest"
    }
}
