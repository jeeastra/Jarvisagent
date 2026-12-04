package com.example.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.JarvisRuntimeConfig
import com.example.features.YouTubeAnalyticsReport
import com.example.features.YouTubeManager
import com.example.ui.theme.JarvisBackground
import com.example.ui.theme.JarvisSuccess
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary
import kotlinx.coroutines.launch

@Composable
fun CreatorAndToolsScreen(
    viewModel: JarvisViewModel,
    config: JarvisRuntimeConfig,
    youtubeReport: YouTubeAnalyticsReport?,
    lastCode: String,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val saimFiles by viewModel.jarvisFiles.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshJarvisFiles() }

    var ytTopic by remember { mutableStateOf("") }
    var ytUploadTitle by remember { mutableStateOf("") }
    var ytUploadTags by remember { mutableStateOf("") }
    var ytPublishAt by remember { mutableStateOf("") }
    var codePrompt by remember { mutableStateOf("") }
    var thumbTitle by remember { mutableStateOf("") }
    var thumbSub by remember { mutableStateOf("") }
    var thumbScale by remember { mutableFloatStateOf(1.0f) }
    var githubInstr by remember { mutableStateOf("") }
    var githubFeedback by remember { mutableStateOf("") }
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

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.uploadYouTubeVideo(
                videoUri = uri,
                title = ytUploadTitle.ifBlank { "SAIM Upload" },
                description = "Uploaded via SAIM",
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

        // 2. Thumbnail PNG Designer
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
                        Text("SAVE 1280x720 PNG TO PICTURES")
                    }
                }
            }
        }

        // 3. Coding Assistant & GitHub Self-Modification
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

        // 4. Camera Vision, Device Actions & SAIM File Manager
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
                    OutlinedTextField(value = fileNameInput, onValueChange = { fileNameInput = it }, label = { Text("SAIM File Name (e.g. script.txt)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = fileContentInput, onValueChange = { fileContentInput = it }, label = { Text("File Note Content") }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(
                        onClick = {
                            viewModel.saveJarvisNoteFile(fileNameInput, fileContentInput)
                            fileNameInput = ""
                            fileContentInput = ""
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("SAVE TO DOCUMENTS/SAIM")
                    }
                    saimFiles.take(5).forEach { fileLabel ->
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
