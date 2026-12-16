package net.bunny.api.http

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.openapitools.client.infrastructure.ApiClient
import org.openapitools.client.infrastructure.ClientException
import org.openapitools.client.infrastructure.ServerException

/**
 * Escape hatch for the handful of endpoints the OpenAPI generator cannot call.
 *
 * The generator models an optional `application/octet-stream` body as `body: File? = null` but
 * still sends `Content-Type: application/octet-stream`. When that body is left null, its
 * `requestBody` helper matches no branch and throws
 * `UnsupportedOperationException("requestBody currently only supports JSON body, byte body and
 * File body.")` before anything reaches the network — so the "set the thumbnail from a URL"
 * variant of those endpoints can never succeed through the generated client.
 *
 * Rather than each repository re-deriving the workaround, they issue the request here. Everything
 * is taken from the generated client that would otherwise have made the call — same base URL,
 * same [okhttp3.OkHttpClient], same `AccessKey` — so timeouts, interceptors and logging behave
 * exactly as they do for every other call.
 *
 * These run inside a `bunnyCatching` block, so the [ClientException] thrown on a non-2xx is
 * translated by the shared error mapper like any generated failure.
 */
internal fun ApiClient.postExpectingSuccess(
    url: String,
    body: RequestBody = ByteArray(0).toRequestBody(null),
    failureMessage: String,
) {
    val builder = Request.Builder()
        .url(url)
        .post(body)
        .header("Accept", "application/json")

    // No AccessKey here: the client this runs on is the instance's, and its interceptor
    // authenticates every request that goes through it.
    client.newCall(builder.build()).execute().use { response ->
        if (!response.isSuccessful) {
            throw ClientException(
                message = serverErrorMessage(response.body?.string().orEmpty()) ?: failureMessage,
                statusCode = response.code,
            )
        }
    }
}

/**
 * Sends a JSON merge patch (RFC 7396) to [url] and returns the response body.
 *
 * The generated client serializes request models with Gson's default of dropping nulls, so it
 * cannot send the `null` that removes a field; [json] is sent exactly as given instead. Like
 * [postExpectingSuccess] it runs on the generated client's own [okhttp3.OkHttpClient], so the
 * `AccessKey`, timeouts and logging are the same as for every other call.
 *
 * A non-2xx response throws [ClientException] (4xx) or [ServerException] (5xx) whose message is
 * the server's reason from the body (see [serverErrorMessage]), or [failureMessage].
 */
internal fun ApiClient.patchJson(
    url: String,
    json: String,
    failureMessage: String,
): String {
    val request = Request.Builder()
        .url(url)
        .patch(json.toRequestBody(MERGE_PATCH_JSON.toMediaType()))
        .header("Accept", "application/json")
        .build()
    client.newCall(request).execute().use { response ->
        val body = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val message = serverErrorMessage(body) ?: failureMessage
            if (response.code >= HTTP_SERVER_ERROR) {
                throw ServerException(message = message, statusCode = response.code)
            }
            throw ClientException(message = message, statusCode = response.code)
        }
        return body
    }
}

/**
 * The human-readable reason in a Stream API error [body], or null when it has none.
 *
 * The API answers in two shapes:
 *
 *  * its own: `{"data": ["Title cannot be null"], "success": false, "message": "Invalid request"}`.
 *    `data` holds the specific reasons; `message` is only the generic summary.
 *  * ASP.NET validation problems (`application/problem+json`):
 *    `{"title": "One or more validation errors occurred.", "errors": {"$.foo": ["…"]}}`.
 *
 * The specific reasons win, joined with "; ". A body that is not JSON is used as is when it is
 * short plain text (not an HTML error page).
 */
internal fun serverErrorMessage(body: String): String? {
    val text = body.trim()
    if (text.isEmpty()) return null
    val json = runCatching { JsonParser.parseString(text) }.getOrNull()
    if (json == null || !json.isJsonObject) {
        return text.takeIf { !it.startsWith("<") && it.length <= MAX_PLAIN_ERROR_LENGTH }
    }
    val obj = json.asJsonObject
    val reasons = buildList {
        obj.get("data")?.let { addStrings(it) }
        obj.get("errors")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()?.forEach { addStrings(it.value) }
    }
    if (reasons.isNotEmpty()) return reasons.joinToString("; ")
    return listOf("message", "Message", "title")
        .firstNotNullOfOrNull { key ->
            obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
}

private fun MutableList<String>.addStrings(element: JsonElement) {
    when {
        element.isJsonArray -> element.asJsonArray.forEach { addStrings(it) }
        element.isJsonPrimitive -> element.asString.takeIf { it.isNotBlank() }?.let { add(it) }
    }
}

private const val MERGE_PATCH_JSON = "application/merge-patch+json"
private const val HTTP_SERVER_ERROR = 500
private const val MAX_PLAIN_ERROR_LENGTH = 300
