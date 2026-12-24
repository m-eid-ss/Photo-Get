package com.example.photosearch

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import org.json.JSONObject
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class Clip(private val context: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val vision by lazy { load("vision_model_q4.onnx") }
    private val text by lazy { load("text_model_quantized.onnx") }
    private val tokenizer by lazy {
        val json = JSONObject(context.assets.open("vocab.json").bufferedReader().readText())
        val vocab = HashMap<String, Int>()
        for (key in json.keys()) vocab[key] = json.getInt(key)
        ClipTokenizer(vocab, context.assets.open("merges.txt").bufferedReader().readLines())
    }

    /** Maps the model straight from the APK, so no second copy is written to storage. */
    private fun load(name: String): OrtSession =
        context.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { channel ->
                val buffer = channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                env.createSession(buffer, OrtSession.SessionOptions().apply {
                    // Up to 4 threads: the slow efficiency cores tend to hold back the fast ones
                    setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors()))
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                })
            }
        }

    /** Loads the image model now, so a broken model is reported once instead of per photo. */
    fun warmUp() { vision }

    /** Averages a few phrasings, which is steadier than a single prompt. */
    fun embedText(query: String): FloatArray {
        val sum = FloatArray(512)
        for (prompt in listOf(query, "a photo of $query", "a picture showing $query")) {
            val ids = tokenizer.encode(prompt)
            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { t ->
                val v = run(text, t, "text_embeds")
                for (i in sum.indices) sum[i] += v[i]
            }
        }
        var squares = 0f
        for (x in sum) squares += x * x
        return FloatArray(sum.size) { sum[it] / sqrt(squares) }
    }

    /** wholeImage keeps everything (with borders); otherwise the center square is used. */
    fun embedImage(source: Bitmap, wholeImage: Boolean): FloatArray {
        // Scale a square region to 224x224 (white behind borders and transparency)
        val side = if (wholeImage) max(source.width, source.height) else min(source.width, source.height)
        val left = (source.width - side) / 2
        val top = (source.height - side) / 2
        val square = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(square).apply {
            drawColor(Color.WHITE)
            drawBitmap(source, Rect(left, top, left + side, top + side), Rect(0, 0, SIZE, SIZE),
                Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val pixels = IntArray(SIZE * SIZE)
        square.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        square.recycle()

        val data = FloatArray(3 * SIZE * SIZE)
        for (i in pixels.indices) {
            for (c in 0..2) {
                val v = ((pixels[i] shr (16 - 8 * c)) and 0xFF) / 255f
                data[c * SIZE * SIZE + i] = (v - MEAN[c]) / STD[c]
            }
        }
        val shape = longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { t ->
            return run(vision, t, "image_embeds")
        }
    }

    private fun run(session: OrtSession, input: OnnxTensor, output: String): FloatArray {
        session.run(mapOf(session.inputNames.first() to input)).use { result ->
            @Suppress("UNCHECKED_CAST")
            val v = (result.get(output).get().value as Array<FloatArray>)[0]
            var sum = 0f
            for (x in v) sum += x * x
            val norm = sqrt(sum)
            return FloatArray(v.size) { v[it] / norm }
        }
    }

    private companion object {
        const val SIZE = 224
        val MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        val STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)
    }
}
