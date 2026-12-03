package com.example.features

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.telephony.SmsManager
import com.example.receivers.JarvisReminderReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ExternalDataTools(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun fetchWeatherPrefetch(city: String = "Delhi"): String = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(city, "UTF-8")
            val geoReq = Request.Builder()
                .url("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1")
                .build()
            val (lat, lon, resolvedName) = client.newCall(geoReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val first = JSONObject(body).optJSONArray("results")?.optJSONObject(0)
                if (first != null) {
                    Triple(
                        first.optDouble("latitude", 28.61),
                        first.optDouble("longitude", 77.20),
                        first.optString("name", city)
                    )
                } else {
                    Triple(28.61, 77.20, city)
                }
            }

            val wxReq = Request.Builder()
                .url("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code")
                .build()
            client.newCall(wxReq).execute().use { resp ->
                val current = JSONObject(resp.body?.string().orEmpty()).optJSONObject("current")
                    ?: return@withContext "Weather data unavailable"
                val temp = current.optDouble("temperature_2m", 0.0)
                val humidity = current.optInt("relative_humidity_2m", 0)
                val wind = current.optDouble("wind_speed_10m", 0.0)
                "Weather ($resolvedName): ${temp}°C, Humidity $humidity%, Wind ${wind} km/h"
            }
        } catch (e: Exception) {
            "Weather fetch error: ${e.message}"
        }
    }

    suspend fun fetchNewsHeadlines(topic: String = "India"): String = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(topic, "UTF-8")
            val req = Request.Builder()
                .url("https://news.google.com/rss/search?q=$encoded&hl=hi&gl=IN&ceid=IN:hi")
                .build()
            client.newCall(req).execute().use { resp ->
                val xml = resp.body?.string().orEmpty()
                val titles = Regex("<title>(.*?)</title>")
                    .findAll(xml)
                    .drop(1) // skip feed title
                    .take(4)
                    .map { it.groupValues[1].replace("<![CDATA[", "").replace("]]>", "").trim() }
                    .toList()
                if (titles.isEmpty()) "No headlines found"
                else "Top News: " + titles.joinToString(" | ")
            }
        } catch (e: Exception) {
            "News fetch error: ${e.message}"
        }
    }

    suspend fun fetchWikipediaSummary(query: String): String = withContext(Dispatchers.IO) {
        try {
            val slug = URLEncoder.encode(query.trim().replace(" ", "_"), "UTF-8")
            val req = Request.Builder()
                .url("https://en.wikipedia.org/api/rest_v1/page/summary/$slug")
                .header("User-Agent", "JarvisAndroid/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext ""
                JSONObject(resp.body?.string().orEmpty()).optString("extract", "").take(500)
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun scheduleReminderAlarm(id: Int, title: String, triggerAtMs: Long) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(context, JarvisReminderReceiver::class.java).putExtra("title", title)
            val pi = PendingIntent.getBroadcast(
                context,
                id,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        } catch (_: Exception) {
        }
    }

    fun openWhatsAppChat(phoneDigits: String, message: String): Boolean {
        return try {
            val cleanPhone = phoneDigits.filter { it.isDigit() }
            val encoded = URLEncoder.encode(message, "UTF-8")
            val uri = Uri.parse("https://wa.me/$cleanPhone?text=$encoded")
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sendSosSms(contactsCsv: String, message: String): Int {
        val contacts = contactsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
        if (contacts.isEmpty()) return 0
        var sent = 0
        try {
            val mgr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            }
            contacts.forEach { number ->
                mgr.sendTextMessage(number, null, message, null, null)
                sent++
            }
        } catch (_: Exception) {
        }
        return sent
    }

    suspend fun generateThumbnailPng(
        titleText: String,
        subtitleText: String,
        accentHex: Int = Color.rgb(255, 140, 26),
        titleScale: Float = 1.0f
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val w = 1280
            val h = 720
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(Color.rgb(5, 6, 10), Color.rgb(22, 18, 32), accentHex),
                    floatArrayOf(0f, 0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

            // Decorative holographic rings
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 6f
                color = Color.argb(110, Color.red(accentHex), Color.green(accentHex), Color.blue(accentHex))
            }
            canvas.drawCircle(w * 0.82f, h * 0.5f, 220f, ringPaint)
            canvas.drawCircle(w * 0.82f, h * 0.5f, 150f, ringPaint)

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 92f * titleScale
                typeface = Typeface.create(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                setShadowLayer(18f, 0f, 6f, Color.BLACK)
            }

            val words = titleText.split(" ")
            val lines = mutableListOf<String>()
            var curr = ""
            for (word in words) {
                val test = if (curr.isEmpty()) word else "$curr $word"
                if (titlePaint.measureText(test) > w * 0.66f) {
                    lines.add(curr)
                    curr = word
                } else curr = test
            }
            if (curr.isNotEmpty()) lines.add(curr)

            var y = 240f
            lines.take(3).forEach { line ->
                canvas.drawText(line, 80f, y, titlePaint)
                y += 108f * titleScale
            }

            if (subtitleText.isNotBlank()) {
                val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accentHex
                    textSize = 46f
                    typeface = Typeface.MONOSPACE
                }
                canvas.drawText(subtitleText.take(40), 80f, y + 36f, subPaint)
            }

            val fileName = "jarvis_thumb_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Jarvis")
                }
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert failed")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            bmp.recycle()
            "Saved to Pictures/Jarvis/$fileName"
        }
    }
}
