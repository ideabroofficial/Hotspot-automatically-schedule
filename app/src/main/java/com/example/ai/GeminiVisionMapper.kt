package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import androidx.annotation.VisibleForTesting
import com.example.Constants
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

data class TileCoordinate(
    val x: Int,
    val y: Int,
    val page: Int = 0
)

data class TileMappingResult(
    val hotspot: TileCoordinate? = null,
    val mobileData: TileCoordinate? = null,
    val airplaneMode: TileCoordinate? = null
) {
    val hasAny: Boolean
        get() = hotspot != null || mobileData != null || airplaneMode != null
}

object GeminiVisionMapper {

    fun mapQuickSettingsTiles(
        screenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        pageIndex: Int = 0
    ): TileMappingResult? {
        if (Constants.GEMINI_API_KEY.isBlank()) return null

        val targetBitmap = if (screenshot.width > 1280) {
            val ratio = 1080f / screenshot.width.toFloat()
            val scaledHeight = (screenshot.height * ratio).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(screenshot, 1080, scaledHeight, true)
        } else {
            screenshot
        }

        val sendWidth = targetBitmap.width.coerceAtLeast(1)
        val sendHeight = targetBitmap.height.coerceAtLeast(1)
        val scaleX = screenWidth.toFloat() / sendWidth.toFloat()
        val scaleY = screenHeight.toFloat() / sendHeight.toFloat()

        val jpegBytes = ByteArrayOutputStream().use { baos ->
            targetBitmap.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            baos.toByteArray()
        }
        if (targetBitmap !== screenshot) {
            targetBitmap.recycle()
        }

        val base64Image = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val payload = buildRequestPayload(
            base64Image = base64Image,
            imageWidth = sendWidth,
            imageHeight = sendHeight,
            pageIndex = pageIndex
        )

        var conn: HttpURLConnection? = null
        return try {
            val url = URL(Constants.GEMINI_ENDPOINT)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
                os.flush()
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                return null
            }

            val responseBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val text = extractCandidateText(responseBody) ?: return null
            parseMappingJson(
                jsonText = text,
                scaleX = scaleX,
                scaleY = scaleY,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                defaultPage = pageIndex
            )
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun buildRequestPayload(
        base64Image: String,
        imageWidth: Int,
        imageHeight: Int,
        pageIndex: Int
    ): JSONObject {
        val prompt = """
            Analyze this Android Quick Settings screenshot (${imageWidth}x${imageHeight} pixels, origin (0,0) at top-left).
            Locate the exact center (x, y) pixel coordinates for these three Quick Settings tiles:
            1. Hotspot (Personal Hotspot, Mobile Hotspot, Wi-Fi hotspot, Portable hotspot, or Tethering)
            2. Mobile Data (Mobile data, Cellular data, or Internet)
            3. Airplane Mode (Airplane mode or Flight mode)

            Return ONLY valid JSON matching this schema:
            {
              "hotspot": {"x": <int>, "y": <int>, "page": $pageIndex} or null,
              "mobile_data": {"x": <int>, "y": <int>, "page": $pageIndex} or null,
              "airplane_mode": {"x": <int>, "y": <int>, "page": $pageIndex} or null
            }
            If a tile is not visible on this screenshot, set its value to null.
            Coordinates must be integers within x=[0,$imageWidth] and y=[0,$imageHeight].
        """.trimIndent()

        val textPart = JSONObject().put("text", prompt)
        val imagePart = JSONObject().put(
            "inlineData",
            JSONObject()
                .put("mimeType", "image/jpeg")
                .put("data", base64Image)
        )

        val parts = JSONArray().put(textPart).put(imagePart)
        val content = JSONObject().put("parts", parts)
        val generationConfig = JSONObject()
            .put("temperature", 0.0)
            .put("responseMimeType", "application/json")

        return JSONObject()
            .put("contents", JSONArray().put(content))
            .put("generationConfig", generationConfig)
    }

    private fun extractCandidateText(responseBody: String): String? {
        return try {
            val root = JSONObject(responseBody)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val content = candidates.getJSONObject(0).optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null
            parts.getJSONObject(0).optString("text", null)
        } catch (_: Exception) {
            null
        }
    }

    @VisibleForTesting
    internal fun parseMappingJson(
        jsonText: String,
        scaleX: Float = 1.0f,
        scaleY: Float = 1.0f,
        screenWidth: Int,
        screenHeight: Int,
        defaultPage: Int = 0
    ): TileMappingResult? {
        val cleaned = jsonText
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        return try {
            val obj = JSONObject(cleaned)
            TileMappingResult(
                hotspot = parseCoordinate(obj, "hotspot", scaleX, scaleY, screenWidth, screenHeight, defaultPage),
                mobileData = parseCoordinate(obj, "mobile_data", scaleX, scaleY, screenWidth, screenHeight, defaultPage),
                airplaneMode = parseCoordinate(obj, "airplane_mode", scaleX, scaleY, screenWidth, screenHeight, defaultPage)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseCoordinate(
        parent: JSONObject,
        key: String,
        scaleX: Float,
        scaleY: Float,
        screenWidth: Int,
        screenHeight: Int,
        defaultPage: Int
    ): TileCoordinate? {
        if (parent.isNull(key)) return null
        val item = parent.optJSONObject(key) ?: return null
        if (!item.has("x") || !item.has("y")) return null
        val rawX = item.optDouble("x", -1.0)
        val rawY = item.optDouble("y", -1.0)
        if (rawX <= 0.0 || rawY <= 0.0) return null

        val mappedX = (rawX * scaleX).roundToInt().coerceIn(1, (screenWidth - 1).coerceAtLeast(1))
        val mappedY = (rawY * scaleY).roundToInt().coerceIn(1, (screenHeight - 1).coerceAtLeast(1))
        val page = item.optInt("page", defaultPage).coerceIn(0, 3)
        return TileCoordinate(x = mappedX, y = mappedY, page = page)
    }
}
