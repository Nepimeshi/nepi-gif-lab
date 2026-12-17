package com.example.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.system.measureTimeMillis

/**
 * Execution provider preference for RIFE 4.9 ONNX inference.
 */
enum class InterpolationExecutionProvider {
    XNNPACK,
    NNAPI
}

/**
 * Current state of the local RIFE 4.9 ONNX model.
 */
sealed class InterpolationModelState {
    data object NotDownloaded : InterpolationModelState()
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long, val progress: Float) : InterpolationModelState()
    data class Ready(val file: File, val sizeBytes: Long) : InterpolationModelState()
    data class Error(val message: String) : InterpolationModelState()
}

/**
 * Manages lazy downloading, SHA-256 verification, resume/retry, and local storage
 * of the RIFE 4.9 ONNX model.
 */
class InterpolationModelManager(private val context: Context) {

    companion object {
        const val MODEL_FILENAME = "rife49.onnx"
        const val MODEL_URL = "https://huggingface.co/edgetools/rife/resolve/main/rife49.onnx"
        const val MODEL_SHA256 = "76e4cef9ab42fa7dd4e8f6e4aba47462051e3faa969e4bca6479784fbab0ac6f"
        const val MODEL_SIZE_BYTES = 21458882L
        const val MODEL_LICENSE = "MIT"
        private const val BUFFER_SIZE = 32 * 1024
        private const val MAX_RETRIES = 3
    }

    private val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    val modelFile: File
        get() = File(modelsDir, MODEL_FILENAME)

    private val partFile: File
        get() = File(modelsDir, "$MODEL_FILENAME.part")

    fun isModelReady(): Boolean {
        val file = modelFile
        return file.exists() && file.length() == MODEL_SIZE_BYTES
    }

    fun getStorageUsageBytes(): Long {
        var total = 0L
        if (modelFile.exists()) total += modelFile.length()
        if (partFile.exists()) total += partFile.length()
        return total
    }

    fun getModelState(): InterpolationModelState {
        return if (isModelReady()) {
            InterpolationModelState.Ready(modelFile, modelFile.length())
        } else {
            InterpolationModelState.NotDownloaded
        }
    }

    fun deleteModel(): Boolean {
        val deletedMain = !modelFile.exists() || modelFile.delete()
        val deletedPart = !partFile.exists() || partFile.delete()
        return deletedMain && deletedPart
    }

    /**
     * Downloads the RIFE 4.9 ONNX model if not already present and verified.
     * Supports HTTP Range resume, retries, cancellation, and SHA-256 verification.
     */
    suspend fun ensureModelDownloaded(
        onProgress: (InterpolationModelState.Downloading) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        if (isModelReady() && verifySha256(modelFile, MODEL_SHA256)) {
            return@withContext Result.success(modelFile)
        }

        var lastError: Exception? = null
        for (attempt in 1..MAX_RETRIES) {
            coroutineContext.ensureActive()
            try {
                downloadWithResume(onProgress)
                if (!verifySha256(partFile, MODEL_SHA256)) {
                    partFile.delete()
                    throw IllegalStateException("SHA-256 verification failed for downloaded RIFE 4.9 model")
                }
                if (modelFile.exists()) {
                    modelFile.delete()
                }
                if (!partFile.renameTo(modelFile)) {
                    partFile.copyTo(modelFile, overwrite = true)
                    partFile.delete()
                }
                return@withContext Result.success(modelFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        Result.failure(lastError ?: IllegalStateException("Failed to download RIFE 4.9 model"))
    }

    private suspend fun downloadWithResume(
        onProgress: (InterpolationModelState.Downloading) -> Unit
    ) {
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            if (existingBytes > 0L) {
                setRequestProperty("Range", "bytes=$existingBytes-")
            }
        }

        try {
            connection.connect()
            val responseCode = connection.responseCode
            val append = responseCode == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            if (!append && responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("HTTP $responseCode while downloading RIFE 4.9 model")
            }

            val totalBytes = if (append) {
                existingBytes + connection.contentLengthLong.coerceAtLeast(0L)
            } else {
                connection.contentLengthLong.takeIf { it > 0L } ?: MODEL_SIZE_BYTES
            }

            var downloaded = if (append) existingBytes else 0L
            connection.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val progress = if (totalBytes > 0L) {
                            (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        onProgress(InterpolationModelState.Downloading(downloaded, totalBytes, progress))
                    }
                    output.flush()
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    fun verifySha256(file: File, expectedHex: String): Boolean {
        if (!file.exists()) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input: InputStream ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
        return actualHex.equals(expectedHex, ignoreCase = true)
    }
}

/**
 * Preprocesses ARGB_8888 Bitmaps into planar RGB [1, 3, H_pad, W_pad] float tensors
 * normalized to [0, 1] with dimensions padded to multiples of 32.
 */
object FramePreprocessor {

    fun padToMultipleOf32(value: Int): Int {
        val rem = value % 32
        return if (rem == 0) value else value + (32 - rem)
    }

    fun bitmapToPlanarRgb(bitmap: Bitmap, reuseBuffer: FloatArray? = null): Triple<FloatArray, Int, Int> {
        val srcW = bitmap.width
        val srcH = bitmap.height
        val padW = padToMultipleOf32(srcW)
        val padH = padToMultipleOf32(srcH)
        val planeSize = padW * padH
        val totalSize = 3 * planeSize
        val out = if (reuseBuffer != null && reuseBuffer.size == totalSize) {
            reuseBuffer
        } else {
            FloatArray(totalSize)
        }

        val pixels = IntArray(srcW * srcH)
        bitmap.getPixels(pixels, 0, srcW, 0, 0, srcW, srcH)

        val inv255 = 1f / 255f
        for (y in 0 until padH) {
            val sy = y.coerceAtMost(srcH - 1)
            val srcRow = sy * srcW
            val dstRow = y * padW
            for (x in 0 until padW) {
                val sx = x.coerceAtMost(srcW - 1)
                val argb = pixels[srcRow + sx]
                val dstIdx = dstRow + x
                out[dstIdx] = ((argb ushr 16) and 0xFF) * inv255
                out[planeSize + dstIdx] = ((argb ushr 8) and 0xFF) * inv255
                out[2 * planeSize + dstIdx] = (argb and 0xFF) * inv255
            }
        }
        return Triple(out, padW, padH)
    }
}

/**
 * Postprocesses planar RGB [1, 3, H_pad, W_pad] float tensors back into ARGB_8888 Bitmaps
 * cropped to the original (width, height).
 */
object FramePostprocessor {

    fun planarRgbToBitmap(
        data: FloatArray,
        padW: Int,
        padH: Int,
        targetW: Int,
        targetH: Int
    ): Bitmap {
        val planeSize = padW * padH
        val pixels = IntArray(targetW * targetH)
        for (y in 0 until targetH) {
            val srcRow = y * padW
            val dstRow = y * targetW
            for (x in 0 until targetW) {
                val srcIdx = srcRow + x
                val r = (data[srcIdx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val g = (data[planeSize + srcIdx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                val b = (data[2 * planeSize + srcIdx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[dstRow + x] = Color.argb(255, r, g, b)
            }
        }
        return Bitmap.createBitmap(pixels, targetW, targetH, Bitmap.Config.ARGB_8888)
    }
}

/**
 * Tracks runtime performance metrics for RIFE 4.9 ONNX inference.
 */
class InterpolationPerformanceMonitor {
    var modelLoadTimeMs: Long = 0L
        internal set
    var interpolatedFramesCount: Int = 0
        private set
    var totalInferenceTimeMs: Long = 0L
        private set

    val averageFrameTimeMs: Double
        get() = if (interpolatedFramesCount > 0) totalInferenceTimeMs.toDouble() / interpolatedFramesCount else 0.0

    val effectiveFps: Double
        get() = if (averageFrameTimeMs > 0.0) 1000.0 / averageFrameTimeMs else 0.0

    internal fun recordFrame(inferenceMs: Long) {
        interpolatedFramesCount++
        totalInferenceTimeMs += inferenceMs
    }

    fun reset() {
        interpolatedFramesCount = 0
        totalInferenceTimeMs = 0L
    }
}

/**
 * Wraps ONNX Runtime Android session lifecycle for RIFE 4.9 ONNX.
 */
class Rife49OnnxInterpolator(
    private val modelFile: File,
    private val provider: InterpolationExecutionProvider = InterpolationExecutionProvider.XNNPACK,
    private val intraOpThreads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
) : AutoCloseable {

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputBuffer0: FloatArray? = null
    private var inputBuffer1: FloatArray? = null
    val performanceMonitor = InterpolationPerformanceMonitor()

    @Synchronized
    fun ensureInitialized() {
        if (session != null) return
        require(modelFile.exists()) { "RIFE 4.9 model file not found: ${modelFile.absolutePath}" }
        val ortEnv = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(intraOpThreads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (provider == InterpolationExecutionProvider.NNAPI) {
                try {
                    addNnapi()
                } catch (_: Throwable) {
                    // Fallback to XNNPACK/CPU if NNAPI is unavailable on this device
                }
            }
        }
        var created: OrtSession? = null
        val loadMs = measureTimeMillis {
            created = ortEnv.createSession(modelFile.absolutePath, opts)
        }
        performanceMonitor.modelLoadTimeMs = loadMs
        env = ortEnv
        session = created
    }

    /**
     * Generates a single intermediate frame between [frame0] and [frame1] at [timestep] in (0, 1).
     */
    @Synchronized
    fun interpolate(frame0: Bitmap, frame1: Bitmap, timestep: Float): Bitmap {
        ensureInitialized()
        val ortEnv = requireNotNull(env)
        val ortSession = requireNotNull(session)

        val targetW = frame0.width
        val targetH = frame0.height
        val aligned1 = if (frame1.width == targetW && frame1.height == targetH) {
            frame1
        } else {
            Bitmap.createScaledBitmap(frame1, targetW, targetH, true)
        }

        val (rgb0, padW, padH) = FramePreprocessor.bitmapToPlanarRgb(frame0, inputBuffer0)
        inputBuffer0 = rgb0
        val (rgb1, _, _) = FramePreprocessor.bitmapToPlanarRgb(aligned1, inputBuffer1)
        inputBuffer1 = rgb1
        if (aligned1 !== frame1) {
            aligned1.recycle()
        }

        val shape = longArrayOf(1L, 3L, padH.toLong(), padW.toLong())
        val tsShape = longArrayOf(1L)

        lateinit var outputBitmap: Bitmap
        val inferMs = measureTimeMillis {
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(rgb0), shape).use { t0 ->
                OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(rgb1), shape).use { t1 ->
                    OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(timestep)), tsShape).use { tts ->
                        ortSession.run(mapOf("img0" to t0, "img1" to t1, "timestep" to tts)).use { result ->
                            val outTensor = result["output"].get() as OnnxTensor
                            val buf = outTensor.floatBuffer
                            val outArr = FloatArray(buf.remaining())
                            buf.get(outArr)
                            outputBitmap = FramePostprocessor.planarRgbToBitmap(outArr, padW, padH, targetW, targetH)
                        }
                    }
                }
            }
        }
        performanceMonitor.recordFrame(inferMs)
        return outputBitmap
    }

    @Synchronized
    override fun close() {
        try {
            session?.close()
        } catch (_: Throwable) {
        }
        session = null
        inputBuffer0 = null
        inputBuffer1 = null
    }
}

/**
 * Coordinates scene-cut detection, duplicate-frame skipping, and multi-step frame interpolation.
 */
object InterpolationScheduler {

    private const val SCENE_CUT_MAD_THRESHOLD = 0.28f
    private const val DUPLICATE_MAD_THRESHOLD = 0.004f

    /**
     * Computes downsampled mean absolute difference in [0, 1] between two bitmaps.
     */
    fun computeMeanAbsoluteDifference(a: Bitmap, b: Bitmap): Float {
        val sampleW = 32
        val sampleH = 32
        val sa = Bitmap.createScaledBitmap(a, sampleW, sampleH, false)
        val sb = Bitmap.createScaledBitmap(b, sampleW, sampleH, false)
        val pa = IntArray(sampleW * sampleH)
        val pb = IntArray(sampleW * sampleH)
        sa.getPixels(pa, 0, sampleW, 0, 0, sampleW, sampleH)
        sb.getPixels(pb, 0, sampleW, 0, 0, sampleW, sampleH)
        if (sa !== a) sa.recycle()
        if (sb !== b) sb.recycle()

        var sum = 0L
        for (i in pa.indices) {
            val c1 = pa[i]
            val c2 = pb[i]
            sum += abs(((c1 ushr 16) and 0xFF) - ((c2 ushr 16) and 0xFF))
            sum += abs(((c1 ushr 8) and 0xFF) - ((c2 ushr 8) and 0xFF))
            sum += abs((c1 and 0xFF) - (c2 and 0xFF))
        }
        return sum.toFloat() / (pa.size * 3f * 255f)
    }

    /**
     * Generates [intermediateCount] frames between [frame0] and [frame1].
     * Automatically guards against scene cuts and duplicate frames.
     */
    suspend fun interpolateBetween(
        interpolator: Rife49OnnxInterpolator,
        frame0: Bitmap,
        frame1: Bitmap,
        intermediateCount: Int
    ): List<Bitmap> = withContext(Dispatchers.Default) {
        if (intermediateCount <= 0) return@withContext emptyList()
        coroutineContext.ensureActive()

        val mad = computeMeanAbsoluteDifference(frame0, frame1)
        if (mad >= SCENE_CUT_MAD_THRESHOLD || mad <= DUPLICATE_MAD_THRESHOLD) {
            // Scene cut or duplicate frame: repeat frame0 instead of morphing across a cut
            return@withContext List(intermediateCount) {
                frame0.copy(Bitmap.Config.ARGB_8888, false)
            }
        }

        val generated = ArrayList<Bitmap>(intermediateCount)
        for (i in 1..intermediateCount) {
            coroutineContext.ensureActive()
            val t = i.toFloat() / (intermediateCount + 1).toFloat()
            generated.add(interpolator.interpolate(frame0, frame1, t))
        }
        generated
    }
}
