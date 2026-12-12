package com.example.data.remote

import org.json.JSONArray
import org.json.JSONObject

/** One app on the shared hub board. */
data class HubApp(
    val id: String,
    val name: String,
    val repo: String,
    val liveUrl: String,
    val previewUrl: String,
    val status: String,
    val progress: Int,
    val updatedBy: String
)

/** One entry in the shared feed (comment, issue, contribution, review, status). */
data class HubPost(
    val id: Long,
    val appId: String,
    val author: String,
    val kind: String,
    val body: String,
    val resolved: Boolean,
    val replyTo: Long?,
    val createdAt: String
)

data class HubMemory(
    val id: Long,
    val topic: String,
    val body: String,
    val source: String,
    val pinned: Boolean
)

data class HubBriefing(
    val recap: String,
    val apps: List<HubApp>,
    val watcherReports: List<HubPost>,
    val openIssues: List<HubPost>,
    val latestPosts: List<HubPost>,
    val pinnedMemory: List<HubMemory>
)

/**
 * Talks to the MCP Studio hub (the shared memory + board every AI connects to)
 * through the app's existing [McpClient]. The hub URL carries its own key, so no auth header is needed.
 */
class StudioHubClient(private val mcp: McpClient = McpClient()) {

    private suspend fun call(hubUrl: String, tool: String, args: JSONObject = JSONObject()): Result<String> {
        val res = mcp.callTool(hubUrl, "", "", tool, args.toString())
        if (res.isError) {
            val msg = runCatching {
                JSONObject(res.rawResponse).optJSONObject("result")
                    ?.optJSONArray("content")?.optJSONObject(0)?.optString("text")
            }.getOrNull()
            return Result.failure(IllegalStateException(msg?.ifBlank { null } ?: res.rawResponse.take(300)))
        }
        val text = runCatching {
            JSONObject(res.rawResponse).getJSONObject("result")
                .getJSONArray("content").getJSONObject(0).getString("text")
        }.getOrElse { return Result.failure(IllegalStateException("Unexpected hub reply: ${res.rawResponse.take(300)}")) }
        return Result.success(text)
    }

    suspend fun briefing(hubUrl: String): Result<HubBriefing> = call(hubUrl, "studio_briefing").mapCatching { text ->
        val o = JSONObject(text)
        HubBriefing(
            recap = o.optString("recap"),
            apps = o.optJSONArray("apps").mapObjects(::parseApp),
            watcherReports = o.optJSONArray("watcher_reports").mapObjects(::parsePost),
            openIssues = o.optJSONArray("open_issues").mapObjects(::parsePost),
            latestPosts = o.optJSONArray("latest_posts").mapObjects(::parsePost),
            pinnedMemory = o.optJSONArray("pinned_memory").mapObjects(::parseMemory)
        )
    }

    suspend fun recap(hubUrl: String, sinceHours: Int): Result<String> =
        call(hubUrl, "recap", JSONObject().put("since_hours", sinceHours)).mapCatching { JSONObject(it).optString("recap") }

    suspend fun post(hubUrl: String, author: String, kind: String, body: String, appId: String?, replyTo: Long?): Result<Unit> {
        val args = JSONObject().put("author", author).put("kind", kind).put("body", body)
        if (!appId.isNullOrBlank()) args.put("app_id", appId)
        if (replyTo != null) args.put("reply_to", replyTo)
        return call(hubUrl, "post", args).map { }
    }

    suspend fun remember(hubUrl: String, source: String, topic: String, body: String, pinned: Boolean): Result<Unit> =
        call(hubUrl, "remember", JSONObject().put("source", source).put("topic", topic).put("body", body).put("pinned", pinned)).map { }

    suspend fun resolvePost(hubUrl: String, source: String, id: Long): Result<Unit> =
        call(hubUrl, "resolve_post", JSONObject().put("source", source).put("id", id)).map { }

    suspend fun runWatcher(hubUrl: String): Result<Unit> = call(hubUrl, "run_watcher").map { }

    suspend fun undoLast(hubUrl: String, source: String): Result<String> =
        call(hubUrl, "undo", JSONObject().put("source", source))

    suspend fun upsertApp(
        hubUrl: String, source: String, id: String, name: String, repo: String,
        liveUrl: String, previewUrl: String, status: String, progress: Int
    ): Result<Unit> = call(
        hubUrl, "upsert_app",
        JSONObject().put("source", source).put("id", id).put("name", name).put("repo", repo)
            .put("live_url", liveUrl).put("preview_url", previewUrl).put("status", status).put("progress", progress)
    ).map { }

    private fun parseApp(o: JSONObject) = HubApp(
        id = o.optString("id"), name = o.optString("name"), repo = o.optString("repo"),
        liveUrl = o.optString("live_url"), previewUrl = o.optString("preview_url"),
        status = o.optString("status"), progress = o.optInt("progress"), updatedBy = o.optString("updated_by")
    )

    private fun parsePost(o: JSONObject) = HubPost(
        id = o.optLong("id"), appId = o.optString("app_id").takeUnless { it == "null" }.orEmpty(),
        author = o.optString("author"), kind = o.optString("kind"), body = o.optString("body"),
        resolved = o.optBoolean("resolved"),
        replyTo = if (o.isNull("reply_to")) null else o.optLong("reply_to"),
        createdAt = o.optString("created_at")
    )

    private fun parseMemory(o: JSONObject) = HubMemory(
        id = o.optLong("id"), topic = o.optString("topic"), body = o.optString("body"),
        source = o.optString("source"), pinned = o.optBoolean("pinned")
    )

    private fun <T> JSONArray?.mapObjects(f: (JSONObject) -> T): List<T> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { i -> optJSONObject(i)?.let(f) }
    }
}
