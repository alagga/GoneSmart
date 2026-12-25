package io.github.alagga.gonesmart

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.sqrt

internal class AudioEncoder(path: String, threads: Int = 2) : java.io.Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(threads)
        it.setInterOpNumThreads(1)
        env.createSession(path, it)
    }
    private val features = AudioFeatures()

    fun encode(clips: List<FloatArray>): ByteArray {
        require(clips.isNotEmpty())
        val combined = FloatArray(AudioFeatures.DIM)
        for (clip in clips) {
            val mel = features.patch(clip)
            OnnxTensor.createTensor(env, FloatBuffer.wrap(mel), longArrayOf(1,128,96)).use { input ->
                session.run(mapOf("melspectrogram" to input), setOf("embeddings")).use { output ->
                    val vector = (output[0].value as Array<*>).single() as FloatArray
                    require(vector.size == combined.size)
                    val norm = sqrt(vector.sumOf { it.toDouble() * it }).toFloat().coerceAtLeast(1e-8f)
                    for (i in vector.indices) combined[i] += vector[i] / norm
                }
            }
        }
        return AudioFeatures.pack(combined)
    }

    override fun close() = session.close()
}
