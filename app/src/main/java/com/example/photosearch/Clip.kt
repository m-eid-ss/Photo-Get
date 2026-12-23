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
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.min
import kotlin.math.sqrt

class Clip(private val context: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val vision by lazy { load("vision_model_quantized.onnx") }
    private val text by lazy { load("text_model_quantized.onnx") }
    private val tokenizer by lazy {
        val json = JSONObject(context.assets.open("vocab.json").bufferedReader().readText())
        val vocab = HashMap<String, Int>()
        for (key in json.keys()) vocab[key] = json.getInt(key)
        ClipTokenizer(vocab, context.assets.open("merges.txt").bufferedReader().readLines())
    }

    private fun load(name: String): OrtSession {
        val file = File(context.filesDir, name)
        if (!file.exists()) {
            val tmp = File(context.filesDir, "$name.tmp")
            context.assets.open(name).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(tmp.renameTo(file)) { "Could not save $name" }
        }
        return env.createSession(file.absolutePath, OrtSession.SessionOptions())
    }

    fun embedText(query: String): FloatArray {
        val ids = tokenizer.encode(query)
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { t ->
            return run(text, t, "text_embeds")
        }
    }

    fun embedImage(source: Bitmap): FloatArray {
        // Center crop to a square, then scale to 224x224 (white behind transparency)
        val side = min(source.width, source.height)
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
