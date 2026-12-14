package com.example.ai

import android.graphics.Bitmap
import android.os.Build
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

enum class AgentGoal {
    ENABLE_HOTSPOT,
    ENABLE_MOBILE_DATA,
    DISABLE_AIRPLANE_MODE,
    SYNC_ALL_COORDINATES
}

enum class AgentActionType {
    TAP,
    SWIPE,
    DRAG,
    WAIT_FOR_UNLOCK,
    DONE
}

data class AgentAction(
    val action: AgentActionType,
    val x1: Int = 0,
    val y1: Int = 0,
    val x2: Int = 0,
    val y2: Int = 0,
    val reason: String = ""
)

object GeminiVisionClient {

    fun mapQuickSettingsTiles(
        screenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        pageIndex: Int = 0
    ): TileMappingResult? {
        if (Constants.GEMINI_API_KEY.isBlank()) return null

        val prepared = prepareScaledImage(screenshot, screenWidth, screenHeight)
        val prompt = """
            Analyze this Android Quick Settings screenshot (${prepared.imageWidth}x${prepared.imageHeight} pixels, origin (0,0) at top-left).
            Device: ${Build.MANUFACTURER}. Goal: SYNC_ALL_COORDINATES.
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
            Coordinates must be integers within x=[0,${prepared.imageWidth}] and y=[0,${prepared.imageHeight}].
        """.trimIndent()

        val text = executeVisionRequest(prompt, prepared.base64Image) ?: return null
        return parseMappingJson(
            jsonText = text,
            scaleX = prepared.scaleX,
            scaleY = prepared.scaleY,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            defaultPage = pageIndex
        )
    }

    fun nextAgentAction(
        screenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        goal: AgentGoal,
        manufacturer: String = Build.MANUFACTURER
    ): AgentAction? {
        if (Constants.GEMINI_API_KEY.isBlank()) return null

        val prepared = prepareScaledImage(screenshot, screenWidth, screenHeight)
        val prompt = buildAgentPrompt(
            width = prepared.imageWidth,
            height = prepared.imageHeight,
            manufacturer = manufacturer,
            goal = goal
        )

        val text = executeVisionRequest(prompt, prepared.base64Image) ?: return null
        return parseAgentActionJson(
            jsonText = text,
            scaleX = prepared.scaleX,
            scaleY = prepared.scaleY,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
    }

    private fun buildAgentPrompt(
        width: Int,
        height: Int,
        manufacturer: String,
        goal: AgentGoal
    ): String = """
        You are an Android UI Vision Navigation Agent. Screen size: ${width}x${height}. Device: $manufacturer. Current Goal: ${goal.name}.
        Analyze the screenshot carefully and return ONLY a JSON object:
        {"action": "TAP" | "SWIPE" | "DRAG" | "WAIT_FOR_UNLOCK" | "DONE", "x1": int, "y1": int, "x2": int, "y2": int, "reason": "short_code"}
        Rules:
        1. If a PIN, Pattern, Password, or Biometric lock screen is blocking access, return WAIT_FOR_UNLOCK.
        2. If a confirmation popup asks to turn off Wi-Fi or confirm Hotspot/Data, return TAP on the positive/OK button.
        3. If the target tile is visible and needs toggling, return TAP on its center (x1, y1).
        4. If the target tile is already in the desired state, return DONE.
        5. If Quick Settings is collapsed or tile is on another page, return SWIPE downward or right-to-left across the tile grid.
        6. If the tile is hidden, TAP the Edit/Pencil (✎) button, find the hidden tile, and return DRAG from hidden tile (x1, y1) into active top grid (x2, y2).
    """.trimIndent()

    private data class PreparedImage(
        val base64Image: String,
        val imageWidth: Int,
        val imageHeight: Int,
        val scaleX: Float,
        val scaleY: Float
    )

    private fun prepareScaledImage(
        screenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int
    ): PreparedImage {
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
        return PreparedImage(
            base64Image = base64Image,
            imageWidth = sendWidth,
            imageHeight = sendHeight,
            scaleX = scaleX,
            scaleY = scaleY
        )
    }

    private fun executeVisionRequest(prompt: String, base64Image: String): String? {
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

        val payload = JSONObject()
            .put("contents", JSONArray().put(content))
            .put("generationConfig", generationConfig)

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

            if (conn.responseCode !in 200..299) {
                return null
            }

            val responseBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            extractCandidateText(responseBody)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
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
        val cleaned = stripCodeFences(jsonText)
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

    @VisibleForTesting
    internal fun parseAgentActionJson(
        jsonText: String,
        scaleX: Float = 1.0f,
        scaleY: Float = 1.0f,
        screenWidth: Int,
        screenHeight: Int
    ): AgentAction? {
        val cleaned = stripCodeFences(jsonText)
        return try {
            val obj = JSONObject(cleaned)
            val actionStr = obj.optString("action", "").trim().uppercase()
            val actionType = when (actionStr) {
                "TAP" -> AgentActionType.TAP
                "SWIPE" -> AgentActionType.SWIPE
                "DRAG" -> AgentActionType.DRAG
                "WAIT_FOR_UNLOCK" -> AgentActionType.WAIT_FOR_UNLOCK
                "DONE" -> AgentActionType.DONE
                else -> return null
            }

            val maxX = (screenWidth - 1).coerceAtLeast(1)
            val maxY = (screenHeight - 1).coerceAtLeast(1)

            val x1 = (obj.optDouble("x1", 0.0) * scaleX).roundToInt().coerceIn(0, maxX)
            val y1 = (obj.optDouble("y1", 0.0) * scaleY).roundToInt().coerceIn(0, maxY)
            val x2 = (obj.optDouble("x2", 0.0) * scaleX).roundToInt().coerceIn(0, maxX)
            val y2 = (obj.optDouble("y2", 0.0) * scaleY).roundToInt().coerceIn(0, maxY)
            val reason = obj.optString("reason", "").trim()

            AgentAction(
                action = actionType,
                x1 = x1,
                y1 = y1,
                x2 = x2,
                y2 = y2,
                reason = reason
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun stripCodeFences(raw: String): String = raw
        .trim()
        .removePrefix("```json")
        .removePrefix("```")
        .removeSuffix("```")
        .trim()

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
