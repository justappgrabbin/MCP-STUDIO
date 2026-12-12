package com.example.data.remote

import com.example.domain.model.DeploymentRunInfo
import com.example.domain.model.StudioProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class DeploymentClient(
    private val gitHubClient: GitHubApiClient,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
) {
    suspend fun fetchDeployments(
        project: StudioProject,
        githubPat: String,
        vercelToken: String,
        netlifyToken: String
    ): Result<List<DeploymentRunInfo>> = withContext(Dispatchers.IO) {
        try {
            when (project.deploymentProvider) {
                "VERCEL" -> fetchVercelDeployments(project.deploymentProjectId, vercelToken)
                "NETLIFY" -> fetchNetlifyDeploys(project.deploymentProjectId, netlifyToken)
                "GITHUB_ACTIONS" -> {
                    if (project.repoOwner.isBlank() || project.repoName.isBlank()) {
                        return@withContext Result.success(emptyList())
                    }
                    gitHubClient.listWorkflowRuns(project.repoOwner, project.repoName, githubPat)
                        .map { runs ->
                            runs.map { run ->
                                val state = when {
                                    run.status != "completed" -> run.status.uppercase()
                                    run.conclusion == "success" -> "READY"
                                    else -> run.conclusion.uppercase().ifBlank { "ERROR" }
                                }
                                DeploymentRunInfo(
                                    id = run.id.toString(),
                                    provider = "GITHUB_ACTIONS",
                                    state = state,
                                    url = run.htmlUrl,
                                    branch = run.headBranch,
                                    commitSha = run.headSha,
                                    createdAt = run.createdAt,
                                    commitMessage = run.name
                                )
                            }
                        }
                }
                else -> Result.success(emptyList())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun fetchVercelDeployments(projectId: String, token: String): Result<List<DeploymentRunInfo>> {
        if (token.isBlank()) return Result.failure(IllegalStateException("Vercel token not configured in Connections & Settings."))
        val query = if (projectId.isNotBlank()) "?projectId=$projectId&limit=15" else "?limit=15"
        val req = Request.Builder()
            .url("https://api.vercel.com/v6/deployments$query")
            .header("Authorization", "Bearer ${token.trim()}")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("Vercel HTTP ${resp.code}: ${body.take(300)}"))
            val obj = JSONObject(body)
            val arr = obj.optJSONArray("deployments") ?: JSONArray()
            val list = (0 until arr.length()).map { i ->
                val d = arr.getJSONObject(i)
                val meta = d.optJSONObject("meta")
                val rawUrl = d.optString("url")
                DeploymentRunInfo(
                    id = d.optString("uid"),
                    provider = "VERCEL",
                    state = d.optString("state", "UNKNOWN"),
                    url = if (rawUrl.startsWith("http")) rawUrl else if (rawUrl.isNotBlank()) "https://$rawUrl" else "",
                    branch = meta?.optString("githubCommitRef").orEmpty(),
                    commitSha = meta?.optString("githubCommitSha").orEmpty(),
                    createdAt = d.optLong("created").toString(),
                    commitMessage = meta?.optString("githubCommitMessage").orEmpty()
                )
            }
            return Result.success(list)
        }
    }

    private fun fetchNetlifyDeploys(siteId: String, token: String): Result<List<DeploymentRunInfo>> {
        if (token.isBlank()) return Result.failure(IllegalStateException("Netlify token not configured in Connections & Settings."))
        if (siteId.isBlank()) return Result.failure(IllegalStateException("Netlify Site ID is required on the Project."))
        val req = Request.Builder()
            .url("https://api.netlify.com/api/v1/sites/$siteId/deploys?per_page=15")
            .header("Authorization", "Bearer ${token.trim()}")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) return Result.failure(IllegalStateException("Netlify HTTP ${resp.code}: ${body.take(300)}"))
            val arr = JSONArray(body)
            val list = (0 until arr.length()).map { i ->
                val d = arr.getJSONObject(i)
                DeploymentRunInfo(
                    id = d.optString("id"),
                    provider = "NETLIFY",
                    state = d.optString("state", "unknown").uppercase(),
                    url = d.optString("deploy_ssl_url").ifBlank { d.optString("ssl_url") },
                    branch = d.optString("branch"),
                    commitSha = d.optString("commit_ref"),
                    createdAt = d.optString("created_at"),
                    commitMessage = d.optString("title")
                )
            }
            return Result.success(list)
        }
    }

    suspend fun triggerDeployment(
        project: StudioProject,
        githubPat: String,
        vercelToken: String,
        netlifyToken: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            when (project.deploymentProvider) {
                "NETLIFY" -> {
                    if (netlifyToken.isBlank() || project.deploymentProjectId.isBlank()) {
                        return@withContext Result.failure(IllegalStateException("Configure Netlify token and Site ID first."))
                    }
                    val req = Request.Builder()
                        .url("https://api.netlify.com/api/v1/sites/${project.deploymentProjectId}/builds")
                        .header("Authorization", "Bearer ${netlifyToken.trim()}")
                        .post("{}".toRequestBody("application/json".toMediaType()))
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) return@withContext Result.failure(IllegalStateException("Netlify trigger HTTP ${resp.code}: $body"))
                        Result.success("Netlify build triggered.")
                    }
                }
                "VERCEL" -> {
                    if (vercelToken.isBlank() || project.deploymentProjectId.isBlank()) {
                        return@withContext Result.failure(IllegalStateException("Configure Vercel token and Project ID first."))
                    }
                    val payload = JSONObject().apply {
                        put("name", project.name.lowercase().replace(" ", "-"))
                        put("project", project.deploymentProjectId)
                        put("target", "production")
                        if (project.repoOwner.isNotBlank() && project.repoName.isNotBlank()) {
                            put("gitSource", JSONObject().apply {
                                put("type", "github")
                                put("repo", "${project.repoOwner}/${project.repoName}")
                                put("ref", project.activeBranch)
                            })
                        }
                    }.toString().toRequestBody("application/json".toMediaType())
                    val req = Request.Builder()
                        .url("https://api.vercel.com/v13/deployments")
                        .header("Authorization", "Bearer ${vercelToken.trim()}")
                        .post(payload)
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) return@withContext Result.failure(IllegalStateException("Vercel trigger HTTP ${resp.code}: ${body.take(300)}"))
                        val url = runCatching { JSONObject(body).optString("url") }.getOrDefault("")
                        Result.success("Vercel deployment queued${if (url.isNotBlank()) ": https://$url" else "."}")
                    }
                }
                "GITHUB_ACTIONS" -> {
                    if (githubPat.isBlank()) {
                        return@withContext Result.failure(IllegalStateException("GitHub PAT required to dispatch workflows."))
                    }
                    val listReq = Request.Builder()
                        .url("https://api.github.com/repos/${project.repoOwner}/${project.repoName}/actions/workflows")
                        .header("Authorization", "Bearer ${githubPat.trim()}")
                        .header("Accept", "application/vnd.github+json")
                        .get()
                        .build()
                    httpClient.newCall(listReq).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) return@withContext Result.failure(IllegalStateException("GitHub workflows HTTP ${resp.code}"))
                        val workflows = JSONObject(body).optJSONArray("workflows") ?: JSONArray()
                        if (workflows.length() == 0) {
                            return@withContext Result.failure(IllegalStateException("No GitHub Actions workflows found in repository."))
                        }
                        val firstId = workflows.getJSONObject(0).getLong("id")
                        val dispatchPayload = JSONObject().put("ref", project.activeBranch).toString()
                            .toRequestBody("application/json".toMediaType())
                        val dispReq = Request.Builder()
                            .url("https://api.github.com/repos/${project.repoOwner}/${project.repoName}/actions/workflows/$firstId/dispatches")
                            .header("Authorization", "Bearer ${githubPat.trim()}")
                            .header("Accept", "application/vnd.github+json")
                            .post(dispatchPayload)
                            .build()
                        httpClient.newCall(dispReq).execute().use { dResp ->
                            if (!dResp.isSuccessful) {
                                return@withContext Result.failure(IllegalStateException("Workflow dispatch HTTP ${dResp.code}"))
                            }
                            Result.success("GitHub Actions workflow dispatched on ${project.activeBranch}.")
                        }
                    }
                }
                else -> Result.failure(IllegalStateException("Custom deployment provider relies on external webhook/URL."))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
