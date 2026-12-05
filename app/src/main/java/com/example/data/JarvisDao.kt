package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface JarvisDao {
    // Chat
    @Query("SELECT * FROM chat_messages ORDER BY id ASC")
    fun observeChatMessages(): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages ORDER BY id DESC LIMIT :limit")
    suspend fun getRecentChatMessages(limit: Int = 12): List<ChatMessageEntity>

    @Insert
    suspend fun insertChatMessage(msg: ChatMessageEntity): Long

    @Query("DELETE FROM chat_messages")
    suspend fun clearChat()

    // Memory
    @Query("SELECT * FROM memory_facts ORDER BY updatedAtMs DESC")
    fun observeMemoryFacts(): Flow<List<MemoryFactEntity>>

    @Query("SELECT * FROM memory_facts ORDER BY updatedAtMs DESC")
    suspend fun getAllMemoryFacts(): List<MemoryFactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemoryFact(fact: MemoryFactEntity): Long

    @Query("DELETE FROM memory_facts WHERE id = :id")
    suspend fun deleteMemoryFact(id: Long)

    @Query("DELETE FROM memory_facts WHERE LOWER(key) LIKE '%' || LOWER(:query) || '%' OR LOWER(value) LIKE '%' || LOWER(:query) || '%'")
    suspend fun forgetMemoryMatching(query: String): Int

    @Query("DELETE FROM memory_facts WHERE category IN ('output_rule', 'behavior_rule')")
    suspend fun clearLearnedRules(): Int

    // Trained Tasks (Teach-by-Watching)
    @Query("SELECT * FROM trained_tasks ORDER BY runCount DESC, createdAtMs DESC")
    fun observeTrainedTasks(): Flow<List<TrainedTaskEntity>>

    @Query("SELECT * FROM trained_tasks ORDER BY runCount DESC, createdAtMs DESC")
    suspend fun getAllTrainedTasks(): List<TrainedTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrainedTask(task: TrainedTaskEntity): Long

    @Update
    suspend fun updateTrainedTask(task: TrainedTaskEntity)

    @Query("DELETE FROM trained_tasks WHERE id = :id")
    suspend fun deleteTrainedTask(id: Long)

    // Reminders
    @Query("SELECT * FROM reminders ORDER BY triggerAtMs ASC")
    fun observeReminders(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE isDone = 0 ORDER BY triggerAtMs ASC")
    suspend fun getPendingReminders(): List<ReminderEntity>

    @Insert
    suspend fun insertReminder(reminder: ReminderEntity): Long

    @Query("UPDATE reminders SET isDone = 1 WHERE id = :id")
    suspend fun markReminderDone(id: Long)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteReminder(id: Long)

    // Todos
    @Query("SELECT * FROM todos ORDER BY completed ASC, createdAtMs DESC")
    fun observeTodos(): Flow<List<TodoEntity>>

    @Query("SELECT * FROM todos WHERE completed = 0 ORDER BY createdAtMs DESC")
    suspend fun getPendingTodos(): List<TodoEntity>

    @Insert
    suspend fun insertTodo(todo: TodoEntity): Long

    @Query("UPDATE todos SET completed = :completed WHERE id = :id")
    suspend fun setTodoCompleted(id: Long, completed: Boolean)

    @Query("DELETE FROM todos WHERE id = :id")
    suspend fun deleteTodo(id: Long)

    // Diary
    @Query("SELECT * FROM diary_entries ORDER BY createdAtMs DESC")
    fun observeDiary(): Flow<List<DiaryEntryEntity>>

    @Insert
    suspend fun insertDiary(entry: DiaryEntryEntity): Long

    // Expenses
    @Query("SELECT * FROM expenses ORDER BY timestampMs DESC")
    fun observeExpenses(): Flow<List<ExpenseEntity>>

    @Insert
    suspend fun insertExpense(expense: ExpenseEntity): Long

    // Triggers
    @Query("SELECT * FROM trigger_rules ORDER BY id DESC")
    fun observeTriggers(): Flow<List<TriggerRuleEntity>>

    @Query("SELECT * FROM trigger_rules WHERE enabled = 1")
    suspend fun getEnabledTriggers(): List<TriggerRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrigger(rule: TriggerRuleEntity): Long

    @Query("UPDATE trigger_rules SET lastFiredMs = :ts WHERE id = :id")
    suspend fun updateTriggerFired(id: Long, ts: Long)

    @Query("UPDATE trigger_rules SET enabled = :enabled WHERE id = :id")
    suspend fun setTriggerEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM trigger_rules WHERE id = :id")
    suspend fun deleteTrigger(id: Long)

    // Activity Log
    @Query("SELECT * FROM activity_logs ORDER BY id DESC LIMIT 200")
    fun observeActivityLogs(): Flow<List<ActivityLogEntity>>

    @Insert
    suspend fun insertActivityLog(log: ActivityLogEntity): Long

    @Query("DELETE FROM activity_logs")
    suspend fun clearActivityLogs()

    // UI Undo Stack (max 10)
    @Query("SELECT * FROM ui_snapshots ORDER BY id DESC LIMIT 1")
    suspend fun getLatestUiSnapshot(): UiSnapshotEntity?

    @Insert
    suspend fun insertUiSnapshot(snapshot: UiSnapshotEntity): Long

    @Query("DELETE FROM ui_snapshots WHERE id = :id")
    suspend fun deleteUiSnapshot(id: Long)
}
