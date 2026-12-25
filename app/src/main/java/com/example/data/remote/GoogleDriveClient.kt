package com.example.data.remote

import com.example.domain.model.GoogleDriveFileItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class DriveAuthExpiredException(message: String) : IllegalStateException(message)

class GoogleDriveClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val uploadBaseUrl: String = DEFAULT_UPLOAD_BASE_URL
) {
    private fun authorizedRequest(url: String, accessToken: String): Request.Builder {
        require(accessToken.isNotBlank()) { "Google Drive OAuth token is required." }
        return Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${accessToken.trim()}")
            .header("Accept", "application/json")
            .header("User-Agent", "MCPStudio-Android/1.0")
    }

    private suspend fun executeText(request: Request, maxBytes: Int = 2 * 1024 * 1024): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(request).execute().use { response ->
                    val rawBytes = response.body?.bytes() ?: ByteArray(0)
                    val bodyText = if (rawBytes.size > maxBytes) {
                        String(rawBytes, 0, maxBytes, StandardCharsets.UTF_8)
                    } else {
                        String(rawBytes, StandardCharsets.UTF_8)
                    }
                    if (!response.isSuccessful) {
                        val errMsg = runCatching {
                            JSONObject(bodyText).optJSONObject("error")?.optString("message")
                        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Google Drive HTTP ${response.code}"
                        if (response.code == 401) {
                            return@withContext Result.failure(
                                DriveAuthExpiredException("Google Drive OAuth session expired ($errMsg). Tap Connect Google Drive to refresh.")
                            )
                        }
                        return@withContext Result.failure(IllegalStateException("$errMsg (HTTP ${response.code})"))
                    }
                    Result.success(bodyText)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun listFiles(
        accessToken: String,
        folderId: String = "root",
        query: String = "",
        pageSize: Int = 50
    ): Result<List<GoogleDriveFileItem>> {
        val cleanQuery = query.trim()
        val driveQuery = if (cleanQuery.isNotBlank()) {
            "trashed = false and name contains '${escapeDriveQueryLiteral(cleanQuery)}'"
        } else {
            val safeFolder = folderId.trim().ifBlank { "root" }
            "trashed = false and '${escapeDriveQueryLiteral(safeFolder)}' in parents"
        }
        val fields = "files(id,name,mimeType,size,modifiedTime,webViewLink,parents)"
        val url = buildString {
            append(baseUrl.trimEnd('/'))
            append("/files")
            append("?q=").append(enc(driveQuery))
            append("&fields=").append(enc(fields))
            append("&orderBy=").append(enc("folder,modifiedTime desc"))
            append("&pageSize=").append(pageSize.coerceIn(1, 100))
            append("&supportsAllDrives=true&includeItemsFromAllDrives=true")
        }
        return executeText(authorizedRequest(url, accessToken).get().build()).mapCatching { raw ->
            val root = JSONObject(raw)
            val arr = root.optJSONArray("files") ?: JSONArray()
            (0 until arr.length()).map { idx ->
                parseFileItem(arr.getJSONObject(idx))
            }
        }
    }

    suspend fun readFileContent(
        accessToken: String,
        file: GoogleDriveFileItem
    ): Result<String> {
        if (file.isFolder) {
            return Result.failure(IllegalArgumentException("Cannot read folder '${file.name}' as text. Open it to browse contents."))
        }
        val exportMime = exportMimeTypeFor(file.mimeType)
        val url = if (exportMime != null) {
            "${baseUrl.trimEnd('/')}/files/${enc(file.id)}/export?mimeType=${enc(exportMime)}"
        } else {
            "${baseUrl.trimEnd('/')}/files/${enc(file.id)}?alt=media&supportsAllDrives=true"
        }
        return executeText(authorizedRequest(url, accessToken).get().build())
    }

    suspend fun uploadTextFile(
        accessToken: String,
        fileName: String,
        content: String,
        mimeType: String = "text/markdown",
        parentFolderId: String? = null
    ): Result<GoogleDriveFileItem> {
        val metadata = JSONObject().apply {
            put("name", fileName.trim().ifBlank { "mcp-studio-brief.md" })
            put("mimeType", mimeType)
            if (!parentFolderId.isNullOrBlank() && parentFolderId != "root") {
                put("parents", JSONArray().put(parentFolderId))
            }
        }.toString()

        val multipartBody = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toRequestBody(JSON_MEDIA))
            .addPart(content.toRequestBody(mimeType.toMediaType()))
            .build()

        val url = "${uploadBaseUrl.trimEnd('/')}/files?uploadType=multipart&fields=${enc("id,name,mimeType,size,modifiedTime,webViewLink,parents")}"
        val request = authorizedRequest(url, accessToken)
            .post(multipartBody)
            .build()

        return executeText(request).mapCatching { raw ->
            parseFileItem(JSONObject(raw))
        }
    }

    private fun parseFileItem(obj: JSONObject): GoogleDriveFileItem {
        val parentsJson = obj.optJSONArray("parents")
        val parents = buildList {
            if (parentsJson != null) {
                for (i in 0 until parentsJson.length()) {
                    add(parentsJson.optString(i))
                }
            }
        }
        return GoogleDriveFileItem(
            id = obj.optString("id"),
            name = obj.optString("name"),
            mimeType = obj.optString("mimeType"),
            sizeBytes = obj.optString("size").toLongOrNull() ?: obj.optLong("size", 0L),
            modifiedTime = obj.optString("modifiedTime"),
            webViewLink = obj.optString("webViewLink"),
            parentIds = parents
        )
    }

    private fun escapeDriveQueryLiteral(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val DEFAULT_BASE_URL = "https://www.googleapis.com/drive/v3"
        private const val DEFAULT_UPLOAD_BASE_URL = "https://www.googleapis.com/upload/drive/v3"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun exportMimeTypeFor(driveMimeType: String): String? = when (driveMimeType) {
            "application/vnd.google-apps.document" -> "text/plain"
            "application/vnd.google-apps.spreadsheet" -> "text/csv"
            "application/vnd.google-apps.presentation" -> "text/plain"
            "application/vnd.google-apps.drawing" -> "image/svg+xml"
            "application/vnd.google-apps.script" -> "application/vnd.google-apps.script+json"
            else -> if (driveMimeType.startsWith("application/vnd.google-apps.")) "text/plain" else null
        }

        fun suggestedWorkspaceFileName(file: GoogleDriveFileItem): String {
            val base = file.name.trim().ifBlank { "drive_document" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            return when (file.mimeType) {
                "application/vnd.google-apps.document" -> if (base.endsWith(".txt") || base.endsWith(".md")) base else "$base.txt"
                "application/vnd.google-apps.spreadsheet" -> if (base.endsWith(".csv")) base else "$base.csv"
                "application/vnd.google-apps.presentation" -> if (base.endsWith(".txt")) base else "$base.txt"
                "application/vnd.google-apps.drawing" -> if (base.endsWith(".svg")) base else "$base.svg"
                else -> base
            }
        }
    }
}
