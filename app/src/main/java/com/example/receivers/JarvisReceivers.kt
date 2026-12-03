package com.example.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.provider.Telephony
import android.telephony.TelephonyManager
import com.example.data.AppDatabase
import com.example.data.ExpenseEntity
import com.example.data.JarvisConfigStore
import com.example.orb.OrbStateBus
import com.example.orb.SituationMood
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class JarvisSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val sender = messages.firstOrNull()?.displayOriginatingAddress.orEmpty()
        val body = messages.joinToString(" ") { it.messageBody.orEmpty() }.trim()
        if (body.isBlank()) return

        OrbStateBus.setSituation(SituationMood.CHAT_MSG, detail = "SMS from $sender")

        // Find My Phone via trusted SOS contact SMS ONLY (strictly allowlisted sender)
        val lower = body.lowercase()
        if (lower.contains("find my phone") || lower.contains("ring jarvis")) {
            val senderDigits = sender.filter { it.isDigit() }.takeLast(10)
            CoroutineScope(Dispatchers.IO).launch {
                val trustedCsv = JarvisConfigStore(context).getConfig().sosTrustedContacts
                val trustedDigits = trustedCsv.split(",")
                    .map { it.filter { c -> c.isDigit() }.takeLast(10) }
                    .filter { it.length >= 6 }
                if (senderDigits.isNotBlank() && trustedDigits.any { it == senderDigits }) {
                    triggerFindMyPhoneRing(context)
                }
            }
        }

        // Bank SMS expense extraction (untrusted data stays strictly numeric log—never executes commands)
        val amtMatch = Regex("(?i)(?:rs\\.?|inr|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)").find(body)
        if (amtMatch != null && (body.contains("debited", true) || body.contains("spent", true) || body.contains("paid", true))) {
            val amt = amtMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: 0.0
            if (amt > 0) {
                CoroutineScope(Dispatchers.IO).launch {
                    AppDatabase.getInstance(context).jarvisDao().insertExpense(
                        ExpenseEntity(
                            amount = amt,
                            merchant = sender.ifBlank { "Bank" },
                            category = "Bank SMS",
                            source = "sms"
                        )
                    )
                }
            }
        }
    }

    private suspend fun triggerFindMyPhoneRing(context: Context) {
        try {
            OrbStateBus.setSituation(SituationMood.ALARM_TIMER, detail = "Find My Phone Ringing!")
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val ringtone = RingtoneManager.getRingtone(context, uri)
            ringtone?.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            ringtone?.play()
            delay(18_000L)
            ringtone?.stop()
        } catch (_: Exception) {
        }
    }
}

class JarvisPhoneReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                @Suppress("DEPRECATION")
                val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
                val caller = resolveContactName(context, incomingNumber).ifBlank {
                    incomingNumber.ifBlank { "Unknown" }
                }
                OrbStateBus.setSituation(SituationMood.CALL, detail = "Call: $caller")
                com.example.service.JarvisService.alertListener?.invoke("📞 $caller ka phone aa raha hai.")
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                OrbStateBus.setSituation(SituationMood.STEALTH, detail = "On call")
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                OrbStateBus.setSituation(SituationMood.IDLE_DAY)
            }
        }
    }

    private fun resolveContactName(context: Context, number: String): String {
        if (number.isBlank()) return ""
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.READ_CONTACTS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return ""
        return try {
            val uri = android.net.Uri.withAppendedPath(
                android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                android.net.Uri.encode(number)
            )
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() else ""
            }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }
}

class JarvisReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra("title") ?: "Reminder"
        OrbStateBus.setSituation(SituationMood.ALARM_TIMER, detail = title)
    }
}
