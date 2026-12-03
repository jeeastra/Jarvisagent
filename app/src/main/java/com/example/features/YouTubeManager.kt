package com.example.features

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.ai.AiRouter
import com.example.data.JarvisConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class YouTubeAnalyticsReport(
    val views: Long,
    val estimatedMinutesWatched: Long,
    val avgViewDurationSec: Int,
    val subscribersGained: Int,
    val subscribersLost: Int,
    val topVideoTitle: String,
    val hinglishSummary: String
)

class YouTubeManager(
    private val context: Context,
    private val configStore: JarvisConfigStore,
    private val aiRouter: AiRouter
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    companion object {
        const val REDIRECT_URI = "http://127.0.0.1:8765"
        const val SCOPES = "https://www.googleapis.com/auth/youtube.readonly " +
            "https://www.googleapis.com/auth/yt-analytics.readonly " +
            "https://www.googleapis.com/auth/yt-analytics-monetary.readonly " +
            "https://www.googleapis.com/auth/youtube.force-ssl " +
            "https://www.googleapis.com/auth/youtube.upload"
        const val DAILY_QUOTA_LIMIT = 10_000
    }

    suspend fun startLoopbackOAuthFlow(): Result<String> = withContext(Dispatchers.IO) {
        val secrets = configStore.getSecrets()
        if (secrets.youtubeClientId.isBlank() || secrets.youtubeClientSecret.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Settings me YouTube Client ID aur Client Secret daalo pehle."))
        }

        runCatching {
            val server = ServerSocket(8765, 1, InetAddress.getByName("127.0.0.1"))
            server.soTimeout = 120_000

            val authUrl = "https://accounts.google.com/o/oauth2/v2/auth?" +
                "client_id=${URLEncoder.encode(secrets.youtubeClientId, "UTF-8")}" +
                "&redirect_uri=${URLEncoder.encode(REDIRECT_URI, "UTF-8")}" +
                "&response_type=code" +
                "&scope=${URLEncoder.encode(SCOPES, "UTF-8")}" +
                "&access_type=offline&prompt=consent"

            withContext(Dispatchers.Main) {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
            }

            val code = server.use { ss ->
                ss.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val firstLine = reader.readLine().orEmpty()
                    val codeMatch = Regex("[?&]code=([^&\\s]+)").find(firstLine)?.groupValues?.get(1).orEmpty()
                    val html = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n" +
                        "<html><body style='background:#05060A;color:#FF8C1A;font-family:monospace;padding:32px'><h2>Jarvis YouTube Connected!</h2><p>Ab aap wapas Jarvis app me ja sakte ho.</p></body></html>"
                    sock.getOutputStream().write(html.toByteArray())
                    sock.getOutputStream().flush()
                    java.net.URLDecoder.decode(codeMatch, "UTF-8")
                }
            }

            if (code.isBlank()) throw IllegalStateException("Authorization code receive nahi hua.")

            val form = FormBody.Builder()
                .add("code", code)
                .add("client_id", secrets.youtubeClientId)
                .add("client_secret", secrets.youtubeClientSecret)
                .add("redirect_uri", REDIRECT_URI)
                .add("grant_type", "authorization_code")
                .build()

            val tokenReq = Request.Builder().url("https://oauth2.googleapis.com/token").post(form).build()
            client.newCall(tokenReq).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                val refreshToken = json.optString("refresh_token")
                val accessToken = json.optString("access_token")
                if (refreshToken.isBlank() && accessToken.isBlank()) {
                    throw IllegalStateException("Token exchange failed: ${json.optString("error_description")}")
                }
                if (refreshToken.isNotBlank()) {
                    configStore.saveSecrets(secrets.copy(youtubeRefreshToken = refreshToken))
                }
                "YouTube OAuth connected successfully!"
            }
        }
    }

    private suspend fun getAccessToken(): String {
        val secrets = configStore.getSecrets()
        if (secrets.youtubeRefreshToken.isBlank()) {
            throw IllegalStateException("YouTube login nahi hai. 'YouTube login karo' bolo ya Settings me login karo.")
        }
        val form = FormBody.Builder()
            .add("client_id", secrets.youtubeClientId)
            .add("client_secret", secrets.youtubeClientSecret)
            .add("refresh_token", secrets.youtubeRefreshToken)
            .add("grant_type", "refresh_token")
            .build()
        val req = Request.Builder().url("https://oauth2.googleapis.com/token").post(form).build()
        client.newCall(req).execute().use { resp ->
            val json = JSONObject(resp.body?.string().orEmpty())
            val tok = json.optString("access_token")
            if (tok.isBlank()) throw IllegalStateException("YouTube token refresh failed.")
            return tok
        }
    }

    suspend fun fetchWeeklyReport(): Result<YouTubeAnalyticsReport> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getAccessToken()
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val now = System.currentTimeMillis()
            val endDate = sdf.format(Date(now))
            val startDate = sdf.format(Date(now - 7L * 86_400_000L))

            val analyticsUrl = "https://youtubeanalytics.googleapis.com/v2/reports?" +
                "ids=channel==MINE&startDate=$startDate&endDate=$endDate" +
                "&metrics=views,estimatedMinutesWatched,averageViewDuration,subscribersGained,subscribersLost"

            val req = Request.Builder()
                .url(analyticsUrl)
                .header("Authorization", "Bearer $token")
                .build()

            val row = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Analytics API HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string().orEmpty())
                json.optJSONArray("rows")?.optJSONArray(0)
            }

            val views = row?.optLong(0) ?: 0L
            val mins = row?.optLong(1) ?: 0L
            val avgSec = row?.optInt(2) ?: 0
            val subsGain = row?.optInt(3) ?: 0
            val subsLost = row?.optInt(4) ?: 0

            trackQuotaUsage(2)

            val analysisPrompt = """
                YouTube weekly metrics: Views=$views, WatchMinutes=$mins, AvgDuration=${avgSec}s, SubsGained=$subsGain, SubsLost=$subsLost.
                Explain in crisp natural Hinglish (2-3 sentences) why performance looks like this and give 3 concrete next steps for growth.
            """.trimIndent()
            val hinglish = aiRouter.generateCodeOrAnalysis(analysisPrompt)

            YouTubeAnalyticsReport(
                views = views,
                estimatedMinutesWatched = mins,
                avgViewDurationSec = avgSec,
                subscribersGained = subsGain,
                subscribersLost = subsLost,
                topVideoTitle = "Latest Channel Data",
                hinglishSummary = hinglish
            )
        }
    }

    suspend fun fetchKeywordAndTitleIdeas(topic: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val secrets = configStore.getSecrets()
            var trendingContext = ""
            if (secrets.youtubeApiKey.isNotBlank()) {
                val url = "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&maxResults=5&q=${URLEncoder.encode(topic, "UTF-8")}&key=${secrets.youtubeApiKey}"
                client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val items = JSONObject(resp.body?.string().orEmpty()).optJSONArray("items")
                        val titles = (0 until (items?.length() ?: 0)).mapNotNull { i ->
                            items?.optJSONObject(i)?.optJSONObject("snippet")?.optString("title")
                        }
                        trendingContext = "Top competing titles: ${titles.joinToString(" | ")}"
                        trackQuotaUsage(100)
                    }
                }
            }
            val prompt = """
                YouTube Growth Coach for creator (topic: "$topic").
                $trendingContext
                Give in Hinglish:
                1) 3 high-CTR A/B title variants
                2) 2-second opening hook idea
                3) Thumbnail text + visual layout idea
                4) Top 6 SEO tags
            """.trimIndent()
            aiRouter.generateCodeOrAnalysis(prompt)
        }
    }

    data class YouTubeCommentItem(
        val commentId: String,
        val author: String,
        val text: String
    )

    suspend fun fetchRecentComments(): Result<Pair<List<YouTubeCommentItem>, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getAccessToken()
            val chanReq = Request.Builder()
                .url("https://www.googleapis.com/youtube/v3/channels?part=id&mine=true")
                .header("Authorization", "Bearer $token")
                .build()
            val channelId = client.newCall(chanReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Channel fetch HTTP ${resp.code}")
                trackQuotaUsage(1)
                JSONObject(resp.body?.string().orEmpty())
                    .optJSONArray("items")?.optJSONObject(0)?.optString("id").orEmpty()
            }
            if (channelId.isBlank()) throw IllegalStateException("YouTube channel ID nahi mila.")

            val cReq = Request.Builder()
                .url("https://www.googleapis.com/youtube/v3/commentThreads?part=snippet&allThreadsRelatedToChannelId=$channelId&maxResults=10&order=time")
                .header("Authorization", "Bearer $token")
                .build()
            val comments = client.newCall(cReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Comments fetch HTTP ${resp.code}")
                trackQuotaUsage(1)
                val items = JSONObject(resp.body?.string().orEmpty()).optJSONArray("items")
                (0 until (items?.length() ?: 0)).mapNotNull { i ->
                    val top = items?.optJSONObject(i)?.optJSONObject("snippet")?.optJSONObject("topLevelComment")
                    val id = top?.optString("id").orEmpty()
                    val sn = top?.optJSONObject("snippet")
                    val author = sn?.optString("authorDisplayName").orEmpty()
                    val text = sn?.optString("textDisplay").orEmpty()
                    if (id.isNotBlank() && text.isNotBlank()) YouTubeCommentItem(id, author, text) else null
                }
            }
            if (comments.isEmpty()) {
                return@runCatching emptyList<YouTubeCommentItem>() to "Channel par koi recent comment nahi mila."
            }
            val joined = comments.take(6).joinToString("\n") { "- ${it.author}: ${it.text}" }
            val prompt = """
                Cluster these latest YouTube comments by sentiment/questions and draft 1 short friendly Hinglish reply for the top comment:
                $joined
            """.trimIndent()
            val summary = aiRouter.generateCodeOrAnalysis(prompt)
            comments to summary
        }
    }

    suspend fun setVideoThumbnail(videoId: String, imageUri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (videoId.isBlank()) throw IllegalStateException("Video ID daalo pehle.")
            val token = getAccessToken()
            val bytes = context.contentResolver.openInputStream(imageUri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Thumbnail image read nahi ho payi.")
            val mime = context.contentResolver.getType(imageUri) ?: "image/png"
            val req = Request.Builder()
                .url("https://www.googleapis.com/upload/youtube/v3/thumbnails/set?videoId=${URLEncoder.encode(videoId.trim(), "UTF-8")}")
                .header("Authorization", "Bearer $token")
                .post(bytes.toRequestBody(mime.toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Thumbnail HTTP ${resp.code}: Custom thumbnail ke liye verified YouTube channel chahiye.")
                }
                trackQuotaUsage(50)
                "Video $videoId par custom thumbnail set ho gaya!"
            }
        }
    }

    suspend fun postCommentReply(commentId: String, replyText: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getAccessToken()
            val payload = JSONObject().apply {
                put("snippet", JSONObject().apply {
                    put("parentId", commentId)
                    put("textOriginal", replyText)
                })
            }
            val req = Request.Builder()
                .url("https://www.googleapis.com/youtube/v3/comments?part=snippet")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Reply post failed HTTP ${resp.code}")
                trackQuotaUsage(50)
                "Comment reply post ho gaya!"
            }
        }
    }

    suspend fun uploadVideoWithMetadata(
        videoUri: Uri,
        title: String,
        description: String,
        tagsCsv: String = "",
        privacyStatus: String = "private",
        publishAtIso: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getAccessToken()
            val bytes = context.contentResolver.openInputStream(videoUri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Video file read nahi ho payi.")
            if (bytes.isEmpty()) throw IllegalStateException("Selected video khali hai.")

            val snippet = JSONObject().apply {
                put("title", title.ifBlank { "Jarvis Upload" })
                put("description", description)
                val tags = tagsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
                if (tags.isNotEmpty()) put("tags", org.json.JSONArray(tags))
                put("categoryId", "22")
            }
            val status = JSONObject().apply {
                if (!publishAtIso.isNullOrBlank()) {
                    put("privacyStatus", "private")
                    put("publishAt", publishAtIso.trim())
                } else {
                    put("privacyStatus", privacyStatus)
                }
            }
            val metadata = JSONObject().apply {
                put("snippet", snippet)
                put("status", status)
            }

            val initReq = Request.Builder()
                .url("https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status")
                .header("Authorization", "Bearer $token")
                .header("X-Upload-Content-Length", bytes.size.toString())
                .header("X-Upload-Content-Type", context.contentResolver.getType(videoUri) ?: "video/mp4")
                .post(metadata.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()

            val uploadUrl = client.newCall(initReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Upload init HTTP ${resp.code}: ${resp.body?.string()?.take(120)}")
                resp.header("Location") ?: throw IllegalStateException("Resumable upload Location header missing")
            }

            val putReq = Request.Builder()
                .url(uploadUrl)
                .put(bytes.toRequestBody((context.contentResolver.getType(videoUri) ?: "video/mp4").toMediaType()))
                .build()

            client.newCall(putReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Video upload HTTP ${resp.code}")
                val id = JSONObject(resp.body?.string().orEmpty()).optString("id")
                trackQuotaUsage(1600)
                "Video upload ho gaya (ID: $id)! Note: Unverified OAuth test app me video private rehta hai jab tak verification na ho."
            }
        }
    }

    suspend fun fetchPlaylists(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getAccessToken()
            val req = Request.Builder()
                .url("https://www.googleapis.com/youtube/v3/playlists?part=snippet,contentDetails&mine=true&maxResults=10")
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Playlists HTTP ${resp.code}")
                trackQuotaUsage(1)
                val items = JSONObject(resp.body?.string().orEmpty()).optJSONArray("items")
                val list = (0 until (items?.length() ?: 0)).mapNotNull { i ->
                    val obj = items?.optJSONObject(i)
                    val title = obj?.optJSONObject("snippet")?.optString("title") ?: return@mapNotNull null
                    val count = obj.optJSONObject("contentDetails")?.optInt("itemCount", 0) ?: 0
                    "$title ($count videos)"
                }
                if (list.isEmpty()) "Channel par koi playlist nahi mili."
                else "Channel Playlists: ${list.joinToString(", ")}"
            }
        }
    }

    suspend fun createPlaylist(title: String, description: String = ""): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = getAccessToken()
            val body = JSONObject().apply {
                put("snippet", JSONObject().put("title", title).put("description", description))
                put("status", JSONObject().put("privacyStatus", "private"))
            }
            val req = Request.Builder()
                .url("https://www.googleapis.com/youtube/v3/playlists?part=snippet,status")
                .header("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Playlist create HTTP ${resp.code}")
                trackQuotaUsage(50)
                "Nayi playlist '$title' ban gayi!"
            }
        }
    }

    suspend fun fetchMetaStats(): Result<String> = withContext(Dispatchers.IO) {
        val secrets = configStore.getSecrets()
        if (secrets.metaAccessToken.isBlank() || secrets.metaAccountId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Settings me Meta Access Token aur Account ID daalo pehle."))
        }
        runCatching {
            val url = "https://graph.facebook.com/v19.0/${secrets.metaAccountId.trim()}?" +
                "fields=name,followers_count,media_count&access_token=${URLEncoder.encode(secrets.metaAccessToken.trim(), "UTF-8")}"
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Meta Graph API HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string().orEmpty())
                val name = json.optString("name", "Instagram/FB")
                val followers = json.optLong("followers_count", 0L)
                val posts = json.optLong("media_count", 0L)
                "Meta ($name): $followers followers, $posts total posts/reels."
            }
        }
    }

    private suspend fun trackQuotaUsage(units: Int) {
        configStore.updateConfig { cfg ->
            cfg.copy(youtubeDailyQuotaUsed = cfg.youtubeDailyQuotaUsed + units)
        }
    }
}
