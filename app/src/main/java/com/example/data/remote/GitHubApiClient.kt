package com.example.data.remote

import android.util.Base64
import com.example.domain.model.GitHubActionRun
import com.example.domain.model.GitHubCommitInfo
import com.example.domain.model.GitHubPrInfo
import com.example.domain.model.RepoBranchInfo
import com.example.domain.model.RepoFileContent
import com.example.domain.model.RepoTreeItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class GitHubApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    private fun buildRequest(url: String, token: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "MCPStudio-Android/1.0")
        if (token.isNotBlank()) {
            builder.header("Authorization", "Bearer ${token.trim()}")
        }
        return builder
    }

    private suspend fun execute(request: Request): Result<String> = withContext(Dispatchers.IO) {
        try {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val msg = runCatching { JSONObject(body).optString("message") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: "GitHub HTTP ${response.code}"
                    return@withContext Result.failure(IllegalStateException("$msg (HTTP ${response.code})"))
                }
                Result.success(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun verifyRepo(owner: String, repo: String, token: String): Result<JSONObject> {
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}"
        return execute(buildRequest(url, token).get().build()).mapCatching { JSONObject(it) }
    }

    suspend fun listBranches(owner: String, repo: String, token: String): Result<List<RepoBranchInfo>> {
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/branches?per_page=50"
        return execute(buildRequest(url, token).get().build()).mapCatching { raw ->
            val arr = JSONArray(raw)
            (0 until arr.length()).map { idx ->
                val obj = arr.getJSONObject(idx)
                val commit = obj.optJSONObject("commit")
                RepoBranchInfo(
                    name = obj.optString("name"),
                    commitSha = commit?.optString("sha").orEmpty(),
                    isProtected = obj.optBoolean("protected", false)
                )
            }
        }
    }

    suspend fun getTree(owner: String, repo: String, branchOrSha: String, token: String): Result<List<RepoTreeItem>> {
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/git/trees/${enc(branchOrSha)}?recursive=1"
        return execute(buildRequest(url, token).get().build()).mapCatching { raw ->
            val obj = JSONObject(raw)
            val tree = obj.optJSONArray("tree") ?: JSONArray()
            (0 until tree.length()).map { idx ->
                val item = tree.getJSONObject(idx)
                RepoTreeItem(
                    path = item.optString("path"),
                    type = item.optString("type"),
                    sha = item.optString("sha"),
                    size = item.optLong("size", 0L)
                )
            }
        }
    }

    suspend fun getFileContent(owner: String, repo: String, path: String, ref: String, token: String): Result<RepoFileContent> {
        val cleanPath = path.trimStart('/')
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/contents/$cleanPath?ref=${enc(ref)}"
        return execute(buildRequest(url, token).get().build()).mapCatching { raw ->
            val obj = JSONObject(raw)
            val encoded = obj.optString("content").replace("\n", "")
            val decoded = if (encoded.isNotBlank() && obj.optString("encoding") == "base64") {
                String(Base64.decode(encoded, Base64.DEFAULT), StandardCharsets.UTF_8)
            } else {
                ""
            }
            RepoFileContent(
                path = obj.optString("path", cleanPath),
                sha = obj.optString("sha"),
                content = decoded,
                htmlUrl = obj.optString("html_url")
            )
        }
    }

    suspend fun listCommits(owner: String, repo: String, branch: String, token: String): Result<List<GitHubCommitInfo>> {
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/commits?sha=${enc(branch)}&per_page=20"
        return execute(buildRequest(url, token).get().build()).mapCatching { raw ->
            val arr = JSONArray(raw)
            (0 until arr.length()).map { idx ->
                val obj = arr.getJSONObject(idx)
                val commitObj = obj.optJSONObject("commit")
                val authorObj = commitObj?.optJSONObject("author")
                GitHubCommitInfo(
                    sha = obj.optString("sha"),
                    message = commitObj?.optString("message").orEmpty(),
                    authorName = authorObj?.optString("name").orEmpty(),
                    timestamp = authorObj?.optString("date").orEmpty()
                )
            }
        }
    }

    suspend fun listPullRequests(owner: String, repo: String, token: String): Result<List<GitHubPrInfo>> {
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/pulls?state=open&per_page=25"
        return execute(buildRequest(url, token).get().build()).mapCatching { raw ->
            val arr = JSONArray(raw)
            (0 until arr.length()).map { idx ->
                val obj = arr.getJSONObject(idx)
                GitHubPrInfo(
                    number = obj.optInt("number"),
                    title = obj.optString("title"),
                    state = obj.optString("state"),
                    headBranch = obj.optJSONObject("head")?.optString("ref").orEmpty(),
                    baseBranch = obj.optJSONObject("base")?.optString("ref").orEmpty(),
                    authorLogin = obj.optJSONObject("user")?.optString("login").orEmpty(),
                    htmlUrl = obj.optString("html_url")
                )
            }
        }
    }

    suspend fun listWorkflowRuns(owner: String, repo: String, token: String): Result<List<GitHubActionRun>> {
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/actions/runs?per_page=15"
        return execute(buildRequest(url, token).get().build()).mapCatching { raw ->
            val obj = JSONObject(raw)
            val runs = obj.optJSONArray("workflow_runs") ?: JSONArray()
            (0 until runs.length()).map { idx ->
                val run = runs.getJSONObject(idx)
                GitHubActionRun(
                    id = run.optLong("id"),
                    name = run.optString("name"),
                    status = run.optString("status"),
                    conclusion = run.optString("conclusion"),
                    headBranch = run.optString("head_branch"),
                    headSha = run.optString("head_sha"),
                    htmlUrl = run.optString("html_url"),
                    createdAt = run.optString("created_at")
                )
            }
        }
    }

    suspend fun inspectFailedRunJobs(owner: String, repo: String, runId: Long, token: String): Result<String> {
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/actions/runs/$runId/jobs"
        return execute(buildRequest(url, token).get().build()).mapCatching { raw ->
            val obj = JSONObject(raw)
            val jobs = obj.optJSONArray("jobs") ?: JSONArray()
            val sb = StringBuilder()
            for (i in 0 until jobs.length()) {
                val job = jobs.getJSONObject(i)
                val conclusion = job.optString("conclusion")
                if (conclusion == "failure" || conclusion == "cancelled" || conclusion.isBlank()) {
                    sb.appendLine("Job: ${job.optString("name")} (${conclusion.ifBlank { job.optString("status") }})")
                    val steps = job.optJSONArray("steps") ?: JSONArray()
                    for (s in 0 until steps.length()) {
                        val step = steps.getJSONObject(s)
                        if (step.optString("conclusion") == "failure") {
                            sb.appendLine("  ✖ Failed step #${step.optInt("number")}: ${step.optString("name")}")
                        }
                    }
                }
            }
            sb.toString().ifBlank { "No failed job steps reported." }
        }
    }

    suspend fun createBranch(owner: String, repo: String, newBranch: String, fromSha: String, token: String): Result<Unit> {
        require(token.isNotBlank()) { "GitHub PAT is required to create branches." }
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/git/refs"
        val payload = JSONObject().apply {
            put("ref", "refs/heads/$newBranch")
            put("sha", fromSha)
        }.toString().toRequestBody(JSON_MEDIA)
        return execute(buildRequest(url, token).post(payload).build()).map { }
    }

    suspend fun commitFile(
        owner: String,
        repo: String,
        path: String,
        branch: String,
        message: String,
        newContent: String,
        existingSha: String?,
        token: String
    ): Result<String> {
        require(token.isNotBlank()) { "GitHub PAT is required to commit files." }
        val cleanPath = path.trimStart('/')
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/contents/$cleanPath"
        val encoded = Base64.encodeToString(newContent.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("message", message)
            put("content", encoded)
            put("branch", branch)
            if (!existingSha.isNullOrBlank()) {
                put("sha", existingSha)
            }
        }.toString().toRequestBody(JSON_MEDIA)
        return execute(buildRequest(url, token).put(payload).build()).mapCatching { raw ->
            JSONObject(raw).optJSONObject("commit")?.optString("sha").orEmpty()
        }
    }

    suspend fun createPullRequest(
        owner: String,
        repo: String,
        title: String,
        body: String,
        headBranch: String,
        baseBranch: String,
        token: String
    ): Result<GitHubPrInfo> {
        require(token.isNotBlank()) { "GitHub PAT is required to open pull requests." }
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/pulls"
        val payload = JSONObject().apply {
            put("title", title)
            put("body", body)
            put("head", headBranch)
            put("base", baseBranch)
        }.toString().toRequestBody(JSON_MEDIA)
        return execute(buildRequest(url, token).post(payload).build()).mapCatching { raw ->
            val obj = JSONObject(raw)
            GitHubPrInfo(
                number = obj.optInt("number"),
                title = obj.optString("title"),
                state = obj.optString("state"),
                headBranch = obj.optJSONObject("head")?.optString("ref").orEmpty(),
                baseBranch = obj.optJSONObject("base")?.optString("ref").orEmpty(),
                authorLogin = obj.optJSONObject("user")?.optString("login").orEmpty(),
                htmlUrl = obj.optString("html_url")
            )
        }
    }

    suspend fun mergePullRequest(
        owner: String,
        repo: String,
        prNumber: Int,
        commitMessage: String,
        token: String
    ): Result<String> {
        require(token.isNotBlank()) { "GitHub PAT is required to merge pull requests." }
        val url = "$BASE_URL/repos/${enc(owner)}/${enc(repo)}/pulls/$prNumber/merge"
        val payload = JSONObject().apply {
            put("commit_message", commitMessage)
            put("merge_method", "squash")
        }.toString().toRequestBody(JSON_MEDIA)
        return execute(buildRequest(url, token).put(payload).build()).mapCatching { raw ->
            JSONObject(raw).optString("sha")
        }
    }

    suspend fun getFileContentAtCommit(owner: String, repo: String, path: String, commitSha: String, token: String): Result<String> {
        return getFileContent(owner, repo, path, commitSha, token).map { it.content }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        private const val BASE_URL = "https://api.github.com"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
