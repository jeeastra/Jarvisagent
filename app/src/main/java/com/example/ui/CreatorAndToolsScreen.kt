package com.example.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.DiaryEntryEntity
import com.example.data.ExpenseEntity
import com.example.data.JarvisRuntimeConfig
import com.example.data.ReminderEntity
import com.example.data.TodoEntity
import com.example.features.YouTubeAnalyticsReport
import com.example.features.YouTubeManager
import com.example.orb.SituationMood
import com.example.ui.theme.JarvisBackground
import com.example.ui.theme.JarvisSuccess
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreatorAndToolsScreen(
    viewModel: JarvisViewModel,
    config: JarvisRuntimeConfig,
    youtubeReport: YouTubeAnalyticsReport?,
    creatorOutput: String,
    lastCode: String,
    reminders: List<ReminderEntity>,
    todos: List<TodoEntity>,
    diaryEntries: List<DiaryEntryEntity>,
    expenses: List<ExpenseEntity>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jarvisFiles by viewModel.jarvisFiles.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshJarvisFiles() }

    var ytTopic by remember { mutableStateOf("") }
    var ytUploadTitle by remember { mutableStateOf("") }
    var ytUploadTags by remember { mutableStateOf("") }
    var ytPublishAt by remember { mutableStateOf("") }
    var codePrompt by remember { mutableStateOf("") }
    var coachPrompt by remember { mutableStateOf("") }
    var thumbTitle by remember { mutableStateOf("") }
    var thumbSub by remember { mutableStateOf("") }
    var thumbScale by remember { mutableFloatStateOf(1.0f) }
    var githubInstr by remember { mutableStateOf("") }
    var githubFeedback by remember { mutableStateOf("") }
    var todoInput by remember { mutableStateOf("") }
    var reminderTitle by remember { mutableStateOf("") }
    var diaryInput by remember { mutableStateOf("") }
    var fileNameInput by remember { mutableStateOf("") }
    var fileContentInput by remember { mutableStateOf("") }

    val ytComments by viewModel.youtubeComments.collectAsStateWithLifecycle()
    val ytCommentsSummary by viewModel.youtubeCommentsSummary.collectAsStateWithLifecycle()
    var ytReplyDraft by remember { mutableStateOf("") }
    var ytThumbVideoId by remember { mutableStateOf("") }

    val thumbPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && ytThumbVideoId.isNotBlank()) {
            viewModel.setYouTubeVideoThumbnail(ytThumbVideoId, uri)
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull()?.let { bmp ->
                viewModel.analyzeVideoOrImageWithVision(
                    "Analyze this thumbnail/video frame for YouTube/Reels viral CTR, composition, hook & text readability in Hinglish.",
                    bmp
                )
            }
        }
    }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.uploadYouTubeVideo(
                videoUri = uri,
                title = ytUploadTitle.ifBlank { "Jarvis Upload" },
                description = "Uploaded via Jarvis Assistant",
                tagsCsv = ytUploadTags,
                publishAtIso = ytPublishAt.takeIf { it.isNotBlank() }
            )
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(JarvisBackground)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 0. 68+ Situation Emoji Orb Showcase
        item {
            val allMoods = remember { SituationMood.entries.filter { it.primaryEmoji.isNotBlank() } }
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.EmojiEmotions, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("ORB SITUATION EMOJIS (${allMoods.size})", style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary)
                    }
                    Text("Tap any emoji to preview it inside the main & floating orb:", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        allMoods.forEach { mood ->
                            Box(
                                modifier = Modifier
                                    .background(JarvisBackground, RoundedCornerShape(8.dp))
                                    .clickable { viewModel.previewMood(mood) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text("${mood.primaryEmoji} ${mood.name.lowercase().take(7)}", fontSize = 12.sp, color = JarvisTextPrimary)
                            }
                        }
                    }
                }
            }
        }

        // 1. YouTube & Meta Creator Command
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.PlayCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("YOUTUBE & META CREATOR", style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary)
                    }
                    Text(
                        text = "Quota today: ${config.youtubeDailyQuotaUsed} / ${YouTubeManager.DAILY_QUOTA_LIMIT} units",
                        style = MaterialTheme.typography.labelSmall,
                        color = JarvisTextMuted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { viewModel.handleUserInput("YouTube login karo") },
                            modifier = Modifier.weight(1f).testTag("youtube_login_button")
                        ) {
                            Text("OAUTH LOGIN")
                        }
                        Button(
                            onClick = { viewModel.handleUserInput("YouTube pichhle hafte ka report") },
                            modifier = Modifier.weight(1f).testTag("youtube_report_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = JarvisBackground)
                        ) {
                            Text("WEEKLY REPORT")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { viewModel.fetchYouTubeComments() }, modifier = Modifier.weight(1f)) {
                            Text("COMMENTS")
                        }
                        OutlinedButton(onClick = { viewModel.fetchYouTubePlaylists() }, modifier = Modifier.weight(1f)) {
                            Text("PLAYLISTS")
                        }
                        OutlinedButton(onClick = { viewModel.fetchMetaStats() }, modifier = Modifier.weight(1f)) {
                            Text("META STATS")
                        }
                    }
                    if (youtubeReport != null) {
                        Text(
                            text = "Views: ${youtubeReport.views} | Watch min: ${youtubeReport.estimatedMinutesWatched} | Subs: +${youtubeReport.subscribersGained}/-${youtubeReport.subscribersLost}\n${youtubeReport.hinglishSummary}",
                            style = MaterialTheme.typography.bodySmall,
                            color = JarvisSuccess
                        )
                    }
                    if (ytCommentsSummary.isNotBlank()) {
                        Text(ytCommentsSummary, style = MaterialTheme.typography.bodySmall, color = JarvisSuccess)
                    }
                    if (ytComments.isNotEmpty()) {
                        val topComment = ytComments.first()
                        Text("Top Comment (${topComment.author}): ${topComment.text.take(100)}", style = MaterialTheme.typography.labelSmall, color = JarvisTextPrimary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(value = ytReplyDraft, onValueChange = { ytReplyDraft = it }, label = { Text("Reply draft") }, modifier = Modifier.weight(1f), singleLine = true)
                            Button(onClick = {
                                viewModel.replyToYouTubeComment(topComment.commentId, ytReplyDraft)
                                ytReplyDraft = ""
                            }) {
                                Text("REPLY")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = ytTopic,
                        onValueChange = { ytTopic = it },
                        label = { Text("Video topic for Title/Hook/SEO Coach") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            if (ytTopic.isNotBlank()) {
                                scope.launch {
                                    viewModel.youtubeManager.fetchKeywordAndTitleIdeas(ytTopic)
                                        .onSuccess { ideas -> viewModel.handleUserInput("Video edit coaching: $ideas") }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("GET TITLES, HOOKS & TAGS")
                    }
                    OutlinedTextField(value = ytUploadTitle, onValueChange = { ytUploadTitle = it }, label = { Text("Upload Video Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = ytUploadTags, onValueChange = { ytUploadTags = it }, label = { Text("Tags (comma-separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = ytPublishAt, onValueChange = { ytPublishAt = it }, label = { Text("Schedule ISO (optional, e.g. 2026-12-10T18:00:00Z)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(
                        onClick = {
                            videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("PICK VIDEO & UPLOAD TO YOUTUBE")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = ytThumbVideoId, onValueChange = { ytThumbVideoId = it }, label = { Text("Video ID for Thumbnail") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedButton(onClick = {
                            if (ytThumbVideoId.isNotBlank()) {
                                thumbPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                        }) {
                            Text("SET THUMB")
                        }
                    }
                }
            }
        }

        // 2. Viral Video Editing Coach (Strictly coaching only — zero editing tools)
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("VIRAL VIDEO EDITING COACH", style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary)
                    }
                    Text(
                        text = "Editing aap CapCut/VN me khud karenge — Jarvis aapko 2-sec hook, cut rhythm, captions safe-zone, retention aur frame feedback dega.",
                        style = MaterialTheme.typography.bodySmall,
                        color = JarvisTextMuted
                    )
                    OutlinedTextField(
                        value = coachPrompt,
                        onValueChange = { coachPrompt = it },
                        label = { Text("Platform, niche & CapCut/VN sawal likho") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (coachPrompt.isNotBlank()) {
                                    viewModel.handleUserInput("Video edit coaching: $coachPrompt")
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("GET COACHING")
                        }
                        OutlinedButton(
                            onClick = {
                                imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("REVIEW FRAME")
                        }
                    }
                    if (creatorOutput.isNotBlank()) {
                        Text(creatorOutput, style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                    }
                }
            }
        }

        // 3. Thumbnail PNG Designer
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Image, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("THUMBNAIL & POSTER DESIGNER", style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary)
                    }
                    OutlinedTextField(value = thumbTitle, onValueChange = { thumbTitle = it }, label = { Text("Headline (e.g. AI SECRET)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = thumbSub, onValueChange = { thumbSub = it }, label = { Text("Subtitle badge") }, modifier = Modifier.fillMaxWidth())
                    Text("Title Size Scale: ${"%.1f".format(thumbScale)}x", style = MaterialTheme.typography.bodySmall, color = JarvisTextMuted)
                    Slider(value = thumbScale, onValueChange = { thumbScale = it }, valueRange = 0.7f..1.5f)
                    Button(
                        onClick = {
                            if (thumbTitle.isNotBlank()) viewModel.generateThumbnail(thumbTitle, thumbSub, thumbScale)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("SAVE 1280x720 PNG TO PICTURES/JARVIS")
                    }
                }
            }
        }

        // 4. Coding Assistant & GitHub Self-Modification
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("CODING & GITHUB SELF-MOD", style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary)
                    }
                    OutlinedTextField(
                        value = codePrompt,
                        onValueChange = { codePrompt = it },
                        label = { Text("Code task (copies output to clipboard)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            if (codePrompt.isNotBlank()) viewModel.handleUserInput("Code likho: $codePrompt")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("GENERATE CODE")
                    }
                    if (lastCode.isNotBlank()) {
                        Text(lastCode.take(500), style = MaterialTheme.typography.bodySmall, color = JarvisSuccess)
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = githubInstr,
                        onValueChange = { githubInstr = it },
                        label = { Text("GitHub Self-Mod change instruction") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { if (githubInstr.isNotBlank()) viewModel.handleUserInput("ye feature jodo: $githubInstr") },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("COMMIT CHANGE")
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    githubFeedback = viewModel.githubManager.downloadAndInstallLatestReleaseApk()
                                        .getOrElse { it.message ?: "Update fail" }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("UPDATE APK")
                        }
                    }
                    if (githubFeedback.isNotBlank()) {
                        Text(githubFeedback, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        // 5. To-Do, Reminders, Diary & Bank SMS Expenses
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("TO-DO, REMINDERS, DIARY & EXPENSES", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = todoInput, onValueChange = { todoInput = it }, label = { Text("New To-Do") }, modifier = Modifier.weight(1f), singleLine = true)
                        Button(onClick = { viewModel.addTodo(todoInput); todoInput = "" }) { Text("ADD") }
                    }
                    todos.take(5).forEach { todo ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = todo.completed, onCheckedChange = { viewModel.toggleTodo(todo.id, it) })
                            Text(todo.title, style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = reminderTitle, onValueChange = { reminderTitle = it }, label = { Text("Reminder (15m)") }, modifier = Modifier.weight(1f), singleLine = true)
                        Button(onClick = { viewModel.addReminder(reminderTitle, 15); reminderTitle = "" }) { Text("SET") }
                    }
                    Text("Active Reminders: ${reminders.size} | Diary entries: ${diaryEntries.size} | Expenses tracked: ₹${expenses.sumOf { it.amount }.toInt()}", style = MaterialTheme.typography.labelSmall, color = JarvisTextMuted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = diaryInput, onValueChange = { diaryInput = it }, label = { Text("Quick Diary Note") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedButton(onClick = { viewModel.addDiaryEntry(diaryInput); diaryInput = "" }) { Text("SAVE") }
                    }
                }
            }
        }

        // 6. Camera Vision, Device Actions & Jarvis File Manager
        item {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("CAMERA VISION & DEVICE TOOLS", style = MaterialTheme.typography.titleMedium, color = JarvisTextPrimary)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { viewModel.launchCameraVision() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CameraAlt, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("CAMERA VISION")
                        }
                        OutlinedButton(
                            onClick = { viewModel.handleUserInput("aaj calendar events") },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("CALENDAR")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { viewModel.handleUserInput("wallpaper badlo") },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("SET WALLPAPER")
                        }
                        OutlinedButton(
                            onClick = { viewModel.handleUserInput("shortcut pin") },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("PIN SHORTCUT")
                        }
                    }
                    OutlinedTextField(value = fileNameInput, onValueChange = { fileNameInput = it }, label = { Text("Jarvis File Name (e.g. script.txt)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = fileContentInput, onValueChange = { fileContentInput = it }, label = { Text("File Note Content") }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(
                        onClick = {
                            viewModel.saveJarvisNoteFile(fileNameInput, fileContentInput)
                            fileNameInput = ""
                            fileContentInput = ""
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("SAVE TO DOCUMENTS/JARVIS")
                    }
                    jarvisFiles.take(5).forEach { fileLabel ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(fileLabel, style = MaterialTheme.typography.bodySmall, color = JarvisTextPrimary)
                            OutlinedButton(onClick = { viewModel.deleteJarvisFile(fileLabel) }) {
                                Text("DEL", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
