package com.example.features

import android.Manifest
import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Environment
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class DeviceToolsHelper(private val context: Context) {

    fun placeCall(numberOrUri: String): Boolean {
        val clean = numberOrUri.trim()
        if (clean.isBlank()) return false
        return try {
            val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
            val intent = Intent(action, Uri.parse("tel:$clean")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun setSystemAlarm(hour: Int, minute: Int, label: String = "Jarvis Alarm"): Boolean {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun setSystemTimer(seconds: Int, label: String = "Jarvis Timer"): Boolean {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(5))
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun readTodayCalendarEvents(): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "Calendar read permission nahi hai."
        }
        return try {
            val start = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
            }.timeInMillis
            val end = start + 86_400_000L
            val cursor = context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART),
                "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?",
                arrayOf(start.toString(), end.toString()),
                "${CalendarContract.Events.DTSTART} ASC"
            )
            val events = mutableListOf<String>()
            val tf = SimpleDateFormat("h:mm a", Locale.getDefault())
            cursor?.use { c ->
                while (c.moveToNext() && events.size < 5) {
                    val title = c.getString(0) ?: "Event"
                    val time = tf.format(Date(c.getLong(1)))
                    events.add("$title ($time)")
                }
            }
            if (events.isEmpty()) "Aaj calendar me koi event nahi hai."
            else "Aaj ke events: ${events.joinToString(", ")}"
        } catch (e: Exception) {
            "Calendar read error: ${e.message}"
        }
    }

    fun insertCalendarEvent(title: String, startMs: Long, durationMin: Int = 30): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return try {
            val calCursor = context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                null
            )
            val calId = calCursor?.use { if (it.moveToFirst()) it.getLong(0) else 1L } ?: 1L
            val values = ContentValues().apply {
                put(CalendarContract.Events.DTSTART, startMs)
                put(CalendarContract.Events.DTEND, startMs + durationMin * 60_000L)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.CALENDAR_ID, calId)
                put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
            }
            context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) != null
        } catch (_: Exception) {
            false
        }
    }

    suspend fun setJarvisWallpaper(accentColor: Int = Color.rgb(255, 140, 26)): Boolean = withContext(Dispatchers.IO) {
        try {
            val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = android.graphics.Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 1080f, 2400f,
                    intArrayOf(Color.rgb(5, 6, 10), Color.rgb(18, 14, 24), accentColor),
                    floatArrayOf(0f, 0.7f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            c.drawRect(0f, 0f, 1080f, 2400f, p)
            WallpaperManager.getInstance(context).setBitmap(bmp)
            bmp.recycle()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun pinJarvisQuickShortcut(): Boolean {
        return try {
            if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
            val shortcut = ShortcutInfoCompat.Builder(context, "jarvis_wake_shortcut")
                .setShortLabel("Wake Jarvis")
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_launcher_foreground))
                .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW))
                .build()
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun listJarvisFiles(): List<String> {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "Jarvis")
        if (!dir.exists()) dir.mkdirs()
        return dir.listFiles()?.map { "${it.name} (${it.length() / 1024} KB)" } ?: emptyList()
    }

    fun saveTextFile(fileName: String, content: String): String {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "Jarvis")
        if (!dir.exists()) dir.mkdirs()
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(dir, safeName)
        file.writeText(content)
        return file.absolutePath
    }

    fun deleteJarvisFile(fileName: String): Boolean {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "Jarvis")
        val safeName = File(fileName).name
        if (safeName.isBlank()) return false
        val target = File(dir, safeName)
        return target.exists() && target.delete()
    }

    fun adjustScreenBrightness(increase: Boolean): Pair<Boolean, String> {
        if (!android.provider.Settings.System.canWrite(context)) {
            return false to "Brightness badalne ke liye Settings me 'Write Settings' permission allow karo."
        }
        return try {
            android.provider.Settings.System.putInt(
                context.contentResolver,
                android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            val current = android.provider.Settings.System.getInt(
                context.contentResolver,
                android.provider.Settings.System.SCREEN_BRIGHTNESS,
                128
            )
            val next = if (increase) (current + 55).coerceAtMost(255) else (current - 55).coerceAtLeast(15)
            android.provider.Settings.System.putInt(
                context.contentResolver,
                android.provider.Settings.System.SCREEN_BRIGHTNESS,
                next
            )
            true to if (increase) "ब्राइटनेस बढ़ा दी।" else "ब्राइटनेस कम कर दी।"
        } catch (e: Exception) {
            false to "Brightness error: ${e.message}"
        }
    }

    fun setAutoRotate(enabled: Boolean): Pair<Boolean, String> {
        if (!android.provider.Settings.System.canWrite(context)) {
            return false to "Auto-rotate ke liye Settings me 'Write Settings' allow karo."
        }
        return try {
            android.provider.Settings.System.putInt(
                context.contentResolver,
                android.provider.Settings.System.ACCELEROMETER_ROTATION,
                if (enabled) 1 else 0
            )
            true to if (enabled) "ऑटो रोटेशन ऑन कर दिया।" else "स्क्रीन रोटेशन लॉक कर दिया।"
        } catch (e: Exception) {
            false to "Rotation error: ${e.message}"
        }
    }

    fun setDndEnabled(enable: Boolean): Pair<Boolean, String> {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            ?: return false to "Notification manager unavailable."
        if (!nm.isNotificationPolicyAccessGranted) {
            return false to "जी, मेरे पास 'Do Not Disturb' (DND) access permission नहीं है। कृपया Settings में जाकर allow कर दीजिए।"
        }
        return try {
            nm.setInterruptionFilter(
                if (enable) android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else android.app.NotificationManager.INTERRUPTION_FILTER_ALL
            )
            true to if (enable) "जी, डू नॉट डिस्टर्ब ऑन कर दिया है।" else "जी, डू नॉट डिस्टर्ब बंद कर दिया है।"
        } catch (e: Exception) {
            false to "DND error: ${e.message}"
        }
    }

    fun hasNotificationPolicyAccess(): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        return nm?.isNotificationPolicyAccessGranted == true
    }

    fun hasWriteSettingsAccess(): Boolean {
        return android.provider.Settings.System.canWrite(context)
    }
}
