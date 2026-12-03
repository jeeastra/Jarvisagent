package com.example.features

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.core.content.FileProvider
import com.example.ai.AiRouter
import com.example.data.ActivityLogEntity
import com.example.data.JarvisConfigStore
import com.example.data.JarvisDao
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class GitHubBuildStatus(
    val runId: Long,
    val status: String,
    val conclusion: String,
    val htmlUrl: String
)

class GitHubSelfModManager(
    private val context: Context,
    private val configStore: JarvisConfigStore,
    private val dao: JarvisDao,
    private val aiRouter: AiRouter
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun proposeAndCommit(
        instruction: String,
        targetFileHint: String = "app/src/main/java/com/example/MainActivity.kt"
    ): Result<String> = withContext(Dispatchers.IO) {
        val cfg = configStore.getConfig()
        val pat = configStore.getSecrets().githubPat
        val repo = cfg.githubOwnerRepo.trim()
        if (pat.isBlank() || !repo.contains("/")) {
            return@withContext Result.failure(IllegalStateException("Settings me GitHub PAT aur owner/repo daalo pehle."))
        }

        runCatching {
            OrbStateBus.setSituation(SituationMood.GITHUB_COMMIT, detail = "Reading repo...")
            val baseBranch = cfg.githubBranch.ifBlank { "main" }
            val fileUrl = "https://api.github.com/repos/$repo/contents/$targetFileHint?ref=$baseBranch"
            val getReq = Request.Builder()
                .url(fileUrl)
                .header("Authorization", "Bearer $pat")
                .header("Accept", "application/vnd.github+json")
                .build()

            var existingSha = ""
            var existingContent = ""
            client.newCall(getReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    existingSha = obj.optString("sha")
                    val b64 = obj.optString("content").replace("\n", "")
                    if (b64.isNotBlank()) {
                        existingContent = String(Base64.decode(b64, Base64.DEFAULT))
                    }
                }
            }

            val codePrompt = """
                Modify this Android source file to fulfill: "$instruction".
                Return ONLY the complete compilable file text with NO markdown fences.
                Current file ($targetFileHint):
                $existingContent
            """.trimIndent()
            val updatedCode = aiRouter.generateCodeOrAnalysis(codePrompt)
                .removePrefix("```kotlin").removePrefix("```").removeSuffix("```").trim()

            val targetBranch = if (cfg.githubDirectToMain) {
                baseBranch
            } else {
                val slug = instruction.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24)
                val newBranch = "jarvis/${slug.ifBlank { "update" }}-${System.currentTimeMillis() % 10000}"
                createBranch(repo, pat, baseBranch, newBranch)
                newBranch
            }

            val encoded = Base64.encodeToString(updatedCode.toByteArray(), Base64.NO_WRAP)
            val putBody = JSONObject().apply {
                put("message", "jarvis: ${instruction.take(64)}")
                put("content", encoded)
                put("branch", targetBranch)
                if (existingSha.isNotBlank()) put("sha", existingSha)
            }
            val putReq = Request.Builder()
                .url("https://api.github.com/repos/$repo/contents/$targetFileHint")
                .header("Authorization", "Bearer $pat")
                .header("Accept", "application/vnd.github+json")
                .put(putBody.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(putReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("GitHub commit failed HTTP ${resp.code}: ${resp.body?.string()?.take(140)}")
                }
            }

            dao.insertActivityLog(
                ActivityLogEntity(
                    category = "GITHUB",
                    emoji = "🐙",
                    summary = "Committed to $repo ($targetBranch): ${instruction.take(50)}"
                )
            )
            OrbStateBus.setSituation(SituationMood.GITHUB_BUILD, detail = "Commit pushed to $targetBranch")
            "Commit push ho gaya branch '$targetBranch' par! Ab GitHub Actions build track kar raha hoon."
        }
    }

    suspend fun pollLatestBuild(onProgress: (String) -> Unit): GitHubBuildStatus? = withContext(Dispatchers.IO) {
        val cfg = configStore.getConfig()
        val pat = configStore.getSecrets().githubPat
        val repo = cfg.githubOwnerRepo.trim()
        if (pat.isBlank() || repo.isBlank()) return@withContext null

        OrbStateBus.setSituation(SituationMood.GITHUB_BUILD, detail = "Tracking build...")
        repeat(15) {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$repo/actions/runs?per_page=1")
                .header("Authorization", "Bearer $pat")
                .header("Accept", "application/vnd.github+json")
                .build()
            val run = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null
                else JSONObject(resp.body?.string().orEmpty()).optJSONArray("workflow_runs")?.optJSONObject(0)
            }
            if (run != null) {
                val status = run.optString("status")
                val conclusion = run.optString("conclusion")
                val url = run.optString("html_url")
                val id = run.optLong("id")
                if (status == "completed") {
                    onProgress("Build $conclusion")
                    return@withContext GitHubBuildStatus(id, status, conclusion, url)
                } else {
                    onProgress("Build chal rahi hai ($status)...")
                }
            }
            delay(10_000L)
        }
        null
    }

    suspend fun pollAndAutoFixBuild(
        originalInstruction: String,
        targetFileHint: String = "app/src/main/java/com/example/MainActivity.kt",
        maxAttempts: Int = 3,
        onProgress: (String) -> Unit
    ): GitHubBuildStatus? = withContext(Dispatchers.IO) {
        var attempt = 1
        while (attempt <= maxAttempts) {
            val status = pollLatestBuild(onProgress) ?: return@withContext null
            if (status.conclusion == "success") {
                OrbStateBus.setSituation(SituationMood.PROUD, detail = "Build succeeded!")
                return@withContext status
            }
            if (attempt == maxAttempts) {
                OrbStateBus.setSituation(SituationMood.ERROR, detail = "Build failed after $maxAttempts tries")
                return@withContext status
            }
            val logs = fetchFailedJobLogs(status.runId)
            onProgress("Build fail hui (Attempt $attempt/$maxAttempts). Error padh ke auto-fix push kar raha hoon...")
            val fixPrompt = "Fix this build/compile error caused while implementing '$originalInstruction'. Error snippet:\n$logs"
            proposeAndCommit(fixPrompt, targetFileHint)
            attempt++
            delay(4_000L)
        }
        null
    }

    private fun fetchFailedJobLogs(runId: Long): String {
        val cfg = runCatching { kotlinx.coroutines.runBlocking { configStore.getConfig() } }.getOrNull() ?: return ""
        val pat = configStore.getSecrets().githubPat
        val repo = cfg.githubOwnerRepo.trim()
        if (pat.isBlank() || repo.isBlank()) return ""
        return try {
            val jobsReq = Request.Builder()
                .url("https://api.github.com/repos/$repo/actions/runs/$runId/jobs")
                .header("Authorization", "Bearer $pat")
                .build()
            val failedJobId = client.newCall(jobsReq).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                val jobs = JSONObject(resp.body?.string().orEmpty()).optJSONArray("jobs") ?: JSONArray()
                (0 until jobs.length()).map { jobs.getJSONObject(it) }
                    .firstOrNull { it.optString("conclusion") == "failure" }
                    ?.optLong("id")
            } ?: return ""
            val logReq = Request.Builder()
                .url("https://api.github.com/repos/$repo/actions/jobs/$failedJobId/logs")
                .header("Authorization", "Bearer $pat")
                .build()
            client.newCall(logReq).execute().use { resp ->
                resp.body?.string()?.takeLast(1800).orEmpty()
            }
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun downloadAndInstallLatestReleaseApk(): Result<String> = withContext(Dispatchers.IO) {
        val cfg = configStore.getConfig()
        val pat = configStore.getSecrets().githubPat
        val repo = cfg.githubOwnerRepo.trim()
        if (pat.isBlank() || repo.isBlank()) {
            return@withContext Result.failure(IllegalStateException("GitHub repo/PAT missing"))
        }

        runCatching {
            val relReq = Request.Builder()
                .url("https://api.github.com/repos/$repo/releases/latest")
                .header("Authorization", "Bearer $pat")
                .header("Accept", "application/vnd.github+json")
                .build()

            val assetUrl = client.newCall(relReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Release fetch HTTP ${resp.code}")
                val assets = JSONObject(resp.body?.string().orEmpty()).optJSONArray("assets") ?: JSONArray()
                (0 until assets.length())
                    .map { assets.getJSONObject(it) }
                    .firstOrNull { it.optString("name").endsWith(".apk") }
                    ?.optString("url")
                    ?: throw IllegalStateException("Koi APK release asset nahi mila")
            }

            val dlReq = Request.Builder()
                .url(assetUrl)
                .header("Authorization", "Bearer $pat")
                .header("Accept", "application/octet-stream")
                .build()
            val apkFile = File(context.cacheDir, "jarvis-update.apk")
            client.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("APK download HTTP ${resp.code}")
                apkFile.writeBytes(resp.body?.bytes() ?: ByteArray(0))
            }

            withContext(Dispatchers.Main) {
                val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(installIntent)
            }
            "APK download ho gaya, Install prompt khol diya hai!"
        }
    }

    suspend fun revertLastJarvisCommit(): Result<String> = withContext(Dispatchers.IO) {
        val cfg = configStore.getConfig()
        val pat = configStore.getSecrets().githubPat
        val repo = cfg.githubOwnerRepo.trim()
        if (pat.isBlank() || repo.isBlank()) {
            return@withContext Result.failure(IllegalStateException("GitHub PAT ya repo missing hai."))
        }
        runCatching {
            val branch = cfg.githubBranch.ifBlank { "main" }
            val commitsReq = Request.Builder()
                .url("https://api.github.com/repos/$repo/commits?sha=$branch&per_page=5")
                .header("Authorization", "Bearer $pat")
                .build()
            val commitsArr = client.newCall(commitsReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Commits fetch HTTP ${resp.code}")
                JSONArray(resp.body?.string().orEmpty())
            }
            if (commitsArr.length() < 2) throw IllegalStateException("Revert ke liye previous commit nahi mila.")
            val latest = commitsArr.getJSONObject(0)
            val parentSha = latest.getJSONArray("parents").getJSONObject(0).getString("sha")
            val parentCommitReq = Request.Builder()
                .url("https://api.github.com/repos/$repo/git/commits/$parentSha")
                .header("Authorization", "Bearer $pat")
                .build()
            val parentTreeSha = client.newCall(parentCommitReq).execute().use { resp ->
                JSONObject(resp.body?.string().orEmpty()).getString("tree")
            }
            val latestSha = latest.getString("sha")
            val newCommitBody = JSONObject().apply {
                put("message", "revert: undo ${latest.optJSONObject("commit")?.optString("message")?.take(40)}")
                put("tree", parentTreeSha)
                put("parents", JSONArray().put(latestSha))
            }
            val postCommit = Request.Builder()
                .url("https://api.github.com/repos/$repo/git/commits")
                .header("Authorization", "Bearer $pat")
                .post(newCommitBody.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val newSha = client.newCall(postCommit).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Revert commit failed HTTP ${resp.code}")
                JSONObject(resp.body?.string().orEmpty()).getString("sha")
            }
            val patchRef = Request.Builder()
                .url("https://api.github.com/repos/$repo/git/refs/heads/$branch")
                .header("Authorization", "Bearer $pat")
                .patch(JSONObject().put("sha", newSha).toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(patchRef).execute().close()
            "Pichhla Jarvis commit safely revert commit ke through wapas kar diya!"
        }
    }

    private fun createBranch(repo: String, pat: String, baseBranch: String, newBranch: String) {
        val refReq = Request.Builder()
            .url("https://api.github.com/repos/$repo/git/ref/heads/$baseBranch")
            .header("Authorization", "Bearer $pat")
            .build()
        val sha = client.newCall(refReq).execute().use { resp ->
            JSONObject(resp.body?.string().orEmpty()).optJSONObject("object")?.optString("sha").orEmpty()
        }
        if (sha.isBlank()) return
        val body = JSONObject().apply {
            put("ref", "refs/heads/$newBranch")
            put("sha", sha)
        }
        val createReq = Request.Builder()
            .url("https://api.github.com/repos/$repo/git/refs")
            .header("Authorization", "Bearer $pat")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(createReq).execute().close()
    }
}
