import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

sealed class AgentApiResult {
    data class Success(val json: JSONObject) : AgentApiResult()
    data class Error(
        val code: Int,
        val kind: String,
        val message: String,
        val retryable: Boolean
    ) : AgentApiResult()
    object Cancelled : AgentApiResult()
}

object FiveApiClient {
    private const val AGENT_STEP_URL = "https://project-five.ai.studio/api/agent-step"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 25_000
    private const val MAX_RETRIES = 2

    private val inFlight = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)

    fun cancelActiveRequest() {
        cancelled.set(true)
        try {
            activeConnection.getAndSet(null)?.disconnect()
        } catch (_: Exception) { }
    }

    fun isRequestInFlight(): Boolean = inFlight.get()

    fun postAgentStep(
        payload: JSONObject,
        isSensitiveAction: Boolean = false
    ): AgentApiResult {
        if (!inFlight.compareAndSet(false, true)) {
            return AgentApiResult.Error(
                code = -1,
                kind = "DUPLICATE",
                message = "Agent request already in progress.",
                retryable = false
            )
        }

        cancelled.set(false)
        try {
            // Basic request validation
            if (!payload.has("goal") || payload.optString("goal").isBlank()) {
                return AgentApiResult.Error(
                    code = -2,
                    kind = "INVALID_REQUEST",
                    message = "Missing agent goal in request payload.",
                    retryable = false
                )
            }

            var attempt = 0
            while (attempt <= MAX_RETRIES) {
                if (cancelled.get()) return AgentApiResult.Cancelled

                val result = executeOnce(payload)
                if (result is AgentApiResult.Success || result is AgentApiResult.Cancelled) {
                    return result
                }

                val err = result as AgentApiResult.Error
                // Never blindly retry sensitive operations
                if (!err.retryable || isSensitiveAction || attempt >= MAX_RETRIES) {
                    return err
                }

                attempt++
                try {
                    Thread.sleep(700L * attempt)
                } catch (_: InterruptedException) {
                    return AgentApiResult.Cancelled
                }
            }

            return AgentApiResult.Error(-3, "UNKNOWN", "Agent request exhausted retries.", false)
        } finally {
            activeConnection.set(null)
            inFlight.set(false)
        }
    }

    private fun executeOnce(payload: JSONObject): AgentApiResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(AGENT_STEP_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }
            activeConnection.set(conn)

            if (cancelled.get()) return AgentApiResult.Cancelled

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { br -> br.readText() }
            }.orEmpty()

            if (cancelled.get()) return AgentApiResult.Cancelled

            if (code in 200..299) {
                if (body.isBlank()) {
                    return AgentApiResult.Error(code, "EMPTY_BODY", "Server returned empty response.", true)
                }
                val parsed = JSONObject(body)
                if (!parsed.has("action") && !parsed.has("status") && !parsed.has("done")) {
                    return AgentApiResult.Error(
                        code,
                        "INVALID_JSON",
                        "Server JSON missing required action/status/done fields.",
                        false
                    )
                }
                AgentApiResult.Success(parsed)
            } else {
                classifyHttpError(code, body)
            }
        } catch (e: SocketTimeoutException) {
            if (cancelled.get()) AgentApiResult.Cancelled
            else AgentApiResult.Error(-10, "TIMEOUT", "Server timed out (${e.message ?: "no details"}).", true)
        } catch (e: Exception) {
            if (cancelled.get()) AgentApiResult.Cancelled
            else AgentApiResult.Error(-11, "NETWORK", "Network error: ${e.message ?: e.javaClass.simpleName}", true)
        } finally {
            try { conn?.disconnect() } catch (_: Exception) { }
            activeConnection.compareAndSet(conn, null)
        }
    }

    private fun classifyHttpError(code: Int, rawBody: String): AgentApiResult.Error {
        val snippet = rawBody.take(180).replace("\n", " ").trim()
        return when (code) {
            401 -> AgentApiResult.Error(401, "AUTH_401", "Unauthorized (401). Check server endpoint auth.", false)
            403 -> AgentApiResult.Error(403, "FORBIDDEN_403", "Access forbidden (403). Hosting/auth may be blocking request.", false)
            404 -> AgentApiResult.Error(404, "NOT_FOUND_404", "Endpoint not found (404). Verify /api/agent-step deployment.", false)
            429 -> AgentApiResult.Error(429, "RATE_LIMIT_429", "Rate limited (429). Please wait a moment.", true)
            in 500..599 -> AgentApiResult.Error(code, "SERVER_5XX", "Server error ($code): $snippet", true)
            else -> AgentApiResult.Error(code, "HTTP_$code", "HTTP $code: $snippet", false)
        }
    }
}
