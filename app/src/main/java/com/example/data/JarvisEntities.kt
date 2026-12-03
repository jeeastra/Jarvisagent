package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String, // "user", "assistant", "system", "warning"
    val text: String,
    val emoji: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "memory_facts")
data class MemoryFactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val value: String,
    val category: String = "personal",
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "trained_tasks")
data class TrainedTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val triggerPhrases: String, // comma-separated Hinglish/English phrases
    val targetPackage: String,
    val targetAppLabel: String,
    val stepsJson: String, // JSON array of RecordedStep
    val description: String = "",
    val runCount: Int = 0,
    val avgDurationMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val triggerAtMs: Long,
    val repeatIntervalMs: Long = 0L, // 0 = once, 86400000 = daily
    val isDone: Boolean = false
)

@Entity(tableName = "todos")
data class TodoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val completed: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "diary_entries")
data class DiaryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val content: String,
    val moodEmoji: String = "📝",
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "expenses")
data class ExpenseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val amount: Double,
    val merchant: String,
    val category: String = "General",
    val source: String = "manual", // "sms" or "manual"
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "trigger_rules")
data class TriggerRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val eventType: String, // sms, call, notification, app_open, battery_low, overheat, usage_limit, time_of_day
    val matchPattern: String,
    val actionSay: String,
    val actionCommand: String = "",
    val thresholdMinutes: Int = 0,
    val cooldownSeconds: Int = 300,
    val enabled: Boolean = true,
    val lastFiredMs: Long = 0L
)

@Entity(tableName = "activity_logs")
data class ActivityLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String, // "VOICE", "TOOL", "TRAIN", "MONITOR", "GITHUB", "YOUTUBE", "ERROR"
    val emoji: String,
    val summary: String,
    val details: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "ui_snapshots")
data class UiSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uiJson: String,
    val reason: String,
    val timestampMs: Long = System.currentTimeMillis()
)
