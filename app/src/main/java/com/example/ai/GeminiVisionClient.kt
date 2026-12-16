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

    @Volatile
    var lastStatusMessage: String = "Ready (${Constants.GEMINI_MODEL})"
        private set

    fun mapQuickSettingsTiles(
        screenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        pageIndex: Int = 0
    ): TileMappingResult? {
        if (Constants.GEMINI_API_KEY.isBlank()) {
            lastStatusMessage = "Missing API Key"
            return null
        }

        val prepared = prepareScaledImage(screenshot)
        val prompt = """
            Analyze this Android Quick Settings screenshot on a normalized 0..1000 coordinate grid where (0,0) is top-left and (1000,1000) is bottom-right.
            Device: ${Build.MANUFACTURER}. Goal: SYNC_ALL_COORDINATES.
            Locate the exact center (x, y) normalized coordinates [0..1000] for these three Quick Settings tiles:
            1. Hotspot (Personal Hotspot, Mobile Hotspot, Wi-Fi hotspot, Portable hotspot, or Tethering)
            2. Mobile Data (Mobile data, Cellular data, or Internet)
            3. Airplane Mode (Airplane mode or Flight mode)

            Return ONLY valid JSON matching this schema:
            {
              "hotspot": {"x": <int 0..1000>, "y": <int 0..1000>, "page": $pageIndex} or null,
              "mobile_data": {"x": <int 0..1000>, "y": <int 0..1000>, "page": $pageIndex} or null,
              "airplane_mode": {"x": <int 0..1000>, "y": <int 0..1000>, "page": $pageIndex} or null
            }
            If a tile is not visible on this screenshot, set its value to null.
        """.trimIndent()

        val text = executeVisionRequest(prompt, prepared.base64Image) ?: return null
        val parsed = parseMappingJson(
            jsonText = text,
            scaleX = screenWidth.toFloat() / 1000f,
            scaleY = screenHeight.toFloat() / 1000f,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            defaultPage = pageIndex
        )
        lastStatusMessage = if (parsed != null && parsed.hasAny) {
            val found = listOfNotNull(
                parsed.hotspot?.let { "Hotspot" },
                parsed.mobileData?.let { "Data" },
                parsed.airplaneMode?.let { "Airplane" }
            ).joinToString(", ")
            "AI OK ✓ ($found)"
        } else {
            "AI Parse Empty"
        }
        return parsed
    }

    fun nextAgentAction(
        screenshot: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        goal: AgentGoal,
        manufacturer: String = Build.MANUFACTURER
    ): AgentAction? {
        if (Constants.GEMINI_API_KEY.isBlank()) {
            lastStatusMessage = "Missing API Key"
            return null
        }

        val prepared = prepareScaledImage(screenshot)
        val prompt = buildAgentPrompt(
            manufacturer = manufacturer,
            goal = goal
        )

        val text = executeVisionRequest(prompt, prepared.base64Image) ?: return null
        val parsed = parseAgentActionJson(
            jsonText = text,
            scaleX = screenWidth.toFloat() / 1000f,
            scaleY = screenHeight.toFloat() / 1000f,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )
        lastStatusMessage = if (parsed != null) {
            "AI Agent: ${parsed.action.name}"
        } else {
            "AI Agent Parse Error"
        }
        return parsed
    }

    private fun buildAgentPrompt(
        manufacturer: String,
        goal: AgentGoal
    ): String = """
        You are an Android UI Vision Navigation Agent. Use normalized 0..1000 coordinates (0=left/top, 1000=right/bottom). Device: $manufacturer. Current Goal: ${goal.name}.
        Analyze the screenshot carefully and return ONLY a JSON object:
        {"action": "TAP" | "SWIPE" | "DRAG" | "WAIT_FOR_UNLOCK" | "DONE", "x1": int, "y1": int, "x2": int, "y2": int, "reason": "short_code"}
        Rules:
        1. If a PIN, Pattern, Password, or Biometric prompt is blocking access (keypad/pattern dots visible), return WAIT_FOR_UNLOCK.
        2. If a confirmation popup asks to turn off Wi-Fi or confirm Hotspot/Data, return TAP on the positive/OK button center (x1, y1).
        3. If the target tile is visible and needs toggling, return TAP on its center (x1, y1).
        4. If the target tile is already in the desired state, return DONE.
        5. If Quick Settings is collapsed or tile is on another page, return SWIPE downward (500,30 -> 500,480) or right-to-left (850,300 -> 150,300).
        6. If the tile is hidden, TAP the Edit/Pencil button, find the hidden tile, and return DRAG from hidden tile (x1, y1) into active top grid (x2, y2).
    """.trimIndent()

    private data class PreparedImage(
        val base64Image: String
    )

    private fun prepareScaledImage(screenshot: Bitmap): PreparedImage {
        val targetBitmap = if (screenshot.width > 1280) {
            val ratio = 1080f / screenshot.width.toFloat()
            val scaledHeight = (screenshot.height * ratio).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(screenshot, 1080, scaledHeight, true)
        } else {
            screenshot
        }

        val jpegBytes = ByteArrayOutputStream().use { baos ->
            targetBitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
            baos.toByteArray()
        }
        if (targetBitmap !== screenshot) {
            targetBitmap.recycle()
        }

        return PreparedImage(base64Image = Base64.encodeToString(jpegBytes, Base64.NO_WRAP))
    }

    private fun executeVisionRequest(prompt: String, base64Image: String): String? {
        val firstAttempt = sendVisionHttp(prompt, base64Image, includeThinkingZero = true)
        if (firstAttempt.text != null) return firstAttempt.text
        if (firstAttempt.httpCode == 400) {
            // Retry without thinkingConfig in case endpoint rejects the optional field
            val retry = sendVisionHttp(prompt, base64Image, includeThinkingZero = false)
            return retry.text
        }
        return null
    }

    private data class VisionHttpResult(
        val httpCode: Int,
        val text: String?
    )

    private fun sendVisionHttp(
        prompt: String,
        base64Image: String,
        includeThinkingZero: Boolean
    ): VisionHttpResult {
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
        if (includeThinkingZero) {
            generationConfig.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }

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

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = try {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                } catch (_: Exception) {
                    ""
                }
                val shortErr = errBody.take(90).replace("\n", " ").trim()
                lastStatusMessage = "AI HTTP $code${if (shortErr.isNotEmpty()) ": $shortErr" else ""}"
                return VisionHttpResult(code, null)
            }

            val responseBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val text = extractCandidateText(responseBody)
            if (text == null) {
                lastStatusMessage = "AI Empty Candidate"
            }
            VisionHttpResult(code, text)
        } catch (e: Exception) {
            lastStatusMessage = "AI Error: ${e.javaClass.simpleName}"
            VisionHttpResult(-1, null)
        } finally {
            conn?.disconnect()
        }
    }

    @VisibleForTesting
    internal fun extractCandidateText(responseBody: String): String? {
        return try {
            val root = JSONObject(responseBody)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val content = candidates.getJSONObject(0).optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null

            // Prefer non-thought text parts (Gemini 2.5 Flash thinking compatibility)
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (part.optBoolean("thought", false)) continue
                val txt = part.optString("text", "")
                if (txt.isNotBlank()) return txt
            }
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
