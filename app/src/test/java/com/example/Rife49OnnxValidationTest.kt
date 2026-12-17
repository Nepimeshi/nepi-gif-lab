package com.example

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.system.measureTimeMillis

/**
 * Milestone 1 & 2 validation test for the downloaded RIFE 4.9 ONNX model.
 * Verifies exact input/output tensor names, shapes, types, and real inference output.
 */
class Rife49OnnxValidationTest {

    private val modelFile = File(
        "C:\\Users\\mis\\.gemini\\antigravity\\brain\\36cfbfb9-d9c0-4c02-860a-9c04b83857c3\\scratch\\rife\\rife49.onnx"
    )

    @Test
    fun `rife49 onnx loads and runs real inference with expected tensors`() {
        assumeTrue("Downloaded rife49.onnx not found at ${modelFile.absolutePath}", modelFile.exists())

        val env = OrtEnvironment.getEnvironment()
        val sessionOptions = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

        lateinit var session: OrtSession
        val loadMs = measureTimeMillis {
            session = env.createSession(modelFile.absolutePath, sessionOptions)
        }

        session.use { s ->
            println("RIFE49 loadMs=$loadMs")
            println("Inputs: ${s.inputInfo}")
            println("Outputs: ${s.outputInfo}")

            assertTrue("Expected img0 input", s.inputNames.contains("img0"))
            assertTrue("Expected img1 input", s.inputNames.contains("img1"))
            assertTrue("Expected timestep input", s.inputNames.contains("timestep"))
            assertTrue("Expected output tensor", s.outputNames.contains("output"))

            runInferenceAndAssert(env, s, width = 64, height = 64)
            runInferenceAndAssert(env, s, width = 128, height = 128)
        }
    }

    private fun runInferenceAndAssert(
        env: OrtEnvironment,
        session: OrtSession,
        width: Int,
        height: Int
    ) {
        val planeSize = width * height
        val totalSize = 3 * planeSize
        val img0Data = FloatArray(totalSize)
        val img1Data = FloatArray(totalSize)

        // Create a simple moving vertical bar in RGB [0..1]
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = y * width + x
                val v0 = if (x in 8 until 24) 0.9f else 0.1f
                val v1 = if (x in 24 until 40) 0.9f else 0.1f
                img0Data[idx] = v0
                img0Data[planeSize + idx] = v0 * 0.5f
                img0Data[2 * planeSize + idx] = 0.2f

                img1Data[idx] = v1
                img1Data[planeSize + idx] = v1 * 0.5f
                img1Data[2 * planeSize + idx] = 0.2f
            }
        }

        val shape = longArrayOf(1L, 3L, height.toLong(), width.toLong())
        val tsShape = longArrayOf(1L)

        OnnxTensor.createTensor(env, FloatBuffer.wrap(img0Data), shape).use { t0 ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(img1Data), shape).use { t1 ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(0.5f)), tsShape).use { tts ->
                    val inputs = mapOf("img0" to t0, "img1" to t1, "timestep" to tts)
                    lateinit var result: OrtSession.Result
                    val inferMs = measureTimeMillis {
                        result = session.run(inputs)
                    }
                    result.use { res ->
                        val outTensor = res["output"].get() as OnnxTensor
                        val outInfo = outTensor.info
                        assertEquals(4, outInfo.shape.size)
                        assertEquals(1L, outInfo.shape[0])
                        assertEquals(3L, outInfo.shape[1])
                        assertEquals(height.toLong(), outInfo.shape[2])
                        assertEquals(width.toLong(), outInfo.shape[3])

                        val buf = outTensor.floatBuffer
                        val outArr = FloatArray(buf.remaining())
                        buf.get(outArr)

                        var minVal = Float.MAX_VALUE
                        var maxVal = -Float.MAX_VALUE
                        var diffFromImg0 = 0.0
                        for (i in outArr.indices) {
                            val v = outArr[i]
                            if (v < minVal) minVal = v
                            if (v > maxVal) maxVal = v
                            diffFromImg0 += abs(v - img0Data[i])
                        }
                        val meanDiff = diffFromImg0 / outArr.size
                        println("RIFE49 ${width}x${height} inferMs=$inferMs min=$minVal max=$maxVal meanDiffFromImg0=$meanDiff")
                        assertTrue("Output should differ from img0", meanDiff > 0.01)
                        assertTrue("Output values should be bounded near [0, 1]", minVal >= -0.2f && maxVal <= 1.2f)
                    }
                }
            }
        }
    }
}
