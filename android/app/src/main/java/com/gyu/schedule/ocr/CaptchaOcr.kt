package com.gyu.schedule.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import com.google.gson.Gson
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 端上验证码识别：ddddocr 的 common_old.onnx 模型直接跑在手机上（ONNX Runtime）。
 *
 * 预处理和 ddddocr 保持一致：
 *   - 等比缩放到高度 64（宽度按原图比例）
 *   - 转灰度，像素值 /255
 *   - 输入形状 (1, 1, 64, W)
 * 输出 (T, 1, 8210) 是每个位置的字符打分，逐位置取 argmax 后做 CTC 解码
 * （跳过连续重复、跳过 0 号 blank），再查字符表还原成文字。
 */
object CaptchaOcr {

    private const val MODEL_ASSET = "captcha_model.onnx"
    private const val CHARSET_ASSET = "captcha_charset.json"
    private const val TARGET_HEIGHT = 64

    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var charset: List<String> = emptyList()
    private var inputName: String = "input1"

    @Volatile
    private var unavailable = false

    val isReady: Boolean
        get() = session != null

    @Synchronized
    fun init(context: Context): Boolean {
        if (session != null) return true
        if (unavailable) return false
        return try {
            val assets = context.applicationContext.assets
            loadCharset(assets.open(CHARSET_ASSET).use { it.readBytes().toString(Charsets.UTF_8) })
            initFromModelBytes(assets.open(MODEL_ASSET).use { it.readBytes() })
        } catch (throwable: Throwable) {
            unavailable = true
            false
        }
    }

    @Synchronized
    internal fun loadCharset(json: String): Boolean = try {
        charset = Gson().fromJson(json, Array<String>::class.java).toList()
        charset.isNotEmpty()
    } catch (throwable: Throwable) {
        false
    }

    @Synchronized
    internal fun initFromModelBytes(modelBytes: ByteArray): Boolean = try {
        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
        val created = env.createSession(modelBytes, options)
        inputName = created.inputNames.firstOrNull() ?: "input1"
        environment = env
        session = created
        true
    } catch (throwable: Throwable) {
        unavailable = true
        false
    }

    /** 返回若干候选验证码，4 位的排在前面；识别不出来返回空列表。 */
    fun recognize(bitmap: Bitmap): List<String> {
        if (session == null) return emptyList()
        val candidates = mutableListOf<String>()

        fun add(value: String) {
            val clean = value.filter { it.isLetterOrDigit() }
            if (clean.isNotEmpty() && !candidates.contains(clean)) candidates.add(clean)
        }

        runCatching { add(recognizeBitmap(bitmap, 1)) }
        // 小字体验证码放大两倍再识别一次，提高命中率
        if (candidates.none { it.length == 4 }) {
            runCatching { add(recognizeBitmap(bitmap, 2)) }
        }

        candidates.sortWith(compareBy({ it.length != 4 }, { -it.length }))
        return candidates.take(3)
    }

    private fun recognizeBitmap(source: Bitmap, scale: Int): String {
        if (source.width <= 0 || source.height <= 0) return ""
        val scaled = if (scale == 1) source else
            Bitmap.createScaledBitmap(source, source.width * scale, source.height * scale, true)
        val width = max(1, (scaled.width * TARGET_HEIGHT.toFloat() / scaled.height).roundToInt())
        val resized = Bitmap.createScaledBitmap(scaled, width, TARGET_HEIGHT, true)
        val pixels = IntArray(width * TARGET_HEIGHT)
        resized.getPixels(pixels, 0, width, 0, 0, width, TARGET_HEIGHT)
        return inferFromArgb(pixels, width, TARGET_HEIGHT)
    }

    /**
     * 核心推理：输入已经是缩放好的 ARGB 像素（宽 x 高），输出识别文字。
     * 和 Bitmap 无关，方便单元测试复用。
     */
    internal fun inferFromArgb(pixels: IntArray, width: Int, height: Int): String {
        val session = session ?: return ""
        val env = environment ?: return ""
        if (width <= 0 || height <= 0 || pixels.size < width * height) return ""

        val input = FloatBuffer.allocate(width * height)
        for (index in 0 until width * height) {
            val color = pixels[index]
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            input.put((r * 299 + g * 587 + b * 114) / 1000f / 255f)
        }
        input.rewind()

        OnnxTensor.createTensor(
            env,
            input,
            longArrayOf(1, 1, height.toLong(), width.toLong())
        ).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val output = result.get(0) as? OnnxTensor ?: return ""
                val classes = output.info.shape.last().toInt()
                return decode(output.floatBuffer, classes)
            }
        }
    }

    /** CTC 解码：逐位置取最大份的字符，跳过连续重复与 blank(0)。 */
    internal fun decode(scores: FloatBuffer, classes: Int): String {
        if (classes <= 0) return ""
        val steps = scores.remaining() / classes
        val builder = StringBuilder()
        var previous = -1
        for (step in 0 until steps) {
            var best = 0
            var bestScore = Float.NEGATIVE_INFINITY
            val offset = step * classes
            for (index in 0 until classes) {
                val score = scores.get(offset + index)
                if (score > bestScore) {
                    bestScore = score
                    best = index
                }
            }
            if (best != previous && best != 0) {
                builder.append(charset.getOrElse(best) { "" })
            }
            previous = best
        }
        return builder.toString()
    }

    @Synchronized
    fun release() {
        runCatching { session?.close() }
        session = null
    }
}
