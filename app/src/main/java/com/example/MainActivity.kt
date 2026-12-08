package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.GenerationState
import com.example.ui.ApiKeyTopBar
import com.example.ui.ChatMessageBubble
import com.example.ui.GenerationStatusBanner
import com.example.ui.MediaThumbnailCard
import com.example.ui.StudioOverviewCard
import com.example.ui.theme.BroadcastGold
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.StudioCardBorder
import com.example.ui.theme.StudioCardElevated
import com.example.ui.theme.StudioNavySurface
import com.example.ui.theme.StudioObsidian

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    StudioAppScreen()
                }
            }
        }
    }
}

@Composable
fun StudioAppScreen(viewModel: QuizStudioViewModel = viewModel()) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val prefs = remember { context.getSharedPreferences("QuizPrefs", Context.MODE_PRIVATE) }

    val buildConfigKey = remember {
        BuildConfig.GEMINI_API_KEY
            .trim()
            .takeIf { it.isNotBlank() && it != "MY_GEMINI_API_KEY" }
            .orEmpty()
    }
    var savedApiKey by remember {
        mutableStateOf(
            run {
                val lastInjected = prefs.getString("LAST_BUILD_CONFIG_KEY", "")?.trim().orEmpty()
                val storedUserKey = prefs.getString("GEMINI_API_KEY", "")?.trim().orEmpty()
                when {
                    buildConfigKey.isNotBlank() && buildConfigKey != lastInjected -> {
                        prefs.edit()
                            .putString("LAST_BUILD_CONFIG_KEY", buildConfigKey)
                            .putString("GEMINI_API_KEY", buildConfigKey)
                            .apply()
                        buildConfigKey
                    }
                    storedUserKey.isNotBlank() -> storedUserKey
                    else -> buildConfigKey
                }
            }
        )
    }
    var apiKeyInput by remember { mutableStateOf(savedApiKey) }
    val isConnected = savedApiKey.isNotBlank() && apiKeyInput.trim() == savedApiKey

    var chatInput by remember { mutableStateOf("") }

    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val generationState by viewModel.generationState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size)
        }
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.addUploadedDocuments(context, savedApiKey, uris)
            Toast.makeText(context, "${uris.size} media file(s) attached", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        containerColor = StudioObsidian,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ApiKeyTopBar(
                apiKeyInput = apiKeyInput,
                isConnected = isConnected,
                onApiKeyChange = { apiKeyInput = it },
                onClearKey = {
                    apiKeyInput = ""
                    savedApiKey = ""
                    prefs.edit().remove("GEMINI_API_KEY").apply()
                    Toast.makeText(context, "Old API Key removed", Toast.LENGTH_SHORT).show()
                },
                onConnectSave = {
                    val trimmed = apiKeyInput.trim()
                    if (trimmed.isBlank()) {
                        Toast.makeText(context, "Please paste a valid Gemini API Key", Toast.LENGTH_SHORT).show()
                    } else {
                        prefs.edit().putString("GEMINI_API_KEY", trimmed).apply()
                        savedApiKey = trimmed
                        apiKeyInput = trimmed
                        focusManager.clearFocus()
                        Toast.makeText(context, "Connected! New API Key saved.", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = StudioNavySurface,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Pending attachment thumbnail tray
                    if (viewModel.pendingAttachments.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            viewModel.pendingAttachments.forEach { att ->
                                MediaThumbnailCard(
                                    attachment = att,
                                    videoThumb = viewModel.getCachedVideoThumbnail(att.uri),
                                    showRole = true,
                                    onCycleRole = { viewModel.cycleAttachmentRole(att.id) },
                                    onRemove = { viewModel.removePendingAttachment(att.id) },
                                    onAnalyzeNow = {
                                        viewModel.analyzeReferenceMedia(context, savedApiKey, att)
                                    }
                                )
                            }
                        }
                    }

                    // Dedicated Action Strip: + Upload Media & Create Full GK Video
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                mediaPickerLauncher.launch(arrayOf("image/*", "video/*", "audio/*"))
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.7f)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("upload_media_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AddPhotoAlternate,
                                contentDescription = "Upload Media",
                                tint = ElectricCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "+ Upload Media",
                                color = ElectricCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }

                        // Target Question Count toggle pill (30 Qs = 10+ Min Full HD)
                        Surface(
                            onClick = {
                                viewModel.targetQuestionCount = when (viewModel.targetQuestionCount) {
                                    30 -> 35
                                    35 -> 10
                                    else -> 30
                                }
                            },
                            color = StudioCardElevated,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, StudioCardBorder),
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 9.dp)
                            ) {
                                Text(
                                    text = if (viewModel.targetQuestionCount >= 30) {
                                        "${viewModel.targetQuestionCount} Qs\n10+ Min"
                                    } else {
                                        "${viewModel.targetQuestionCount} Qs\nQuick"
                                    },
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                        }

                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                viewModel.startFullVideoGeneration(context, savedApiKey)
                            },
                            enabled = generationState !is GenerationState.Progress,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BroadcastGold,
                                contentColor = StudioObsidian
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("create_video_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MovieCreation,
                                contentDescription = "Create Full GK Video",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "🎬 Create Full GK Video",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                    }

                    // Chat Input Composer
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = chatInput,
                            onValueChange = { chatInput = it },
                            placeholder = {
                                Text(
                                    "Ask AI (e.g. 'hello' or 'Google se 10 GK question do')...",
                                    fontSize = 13.sp,
                                    maxLines = 1
                                )
                            },
                            maxLines = 3,
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    val msg = chatInput
                                    chatInput = ""
                                    viewModel.sendUserMessage(context, savedApiKey, msg)
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("chat_input")
                        )
                        IconButton(
                            onClick = {
                                val msg = chatInput
                                chatInput = ""
                                focusManager.clearFocus()
                                viewModel.sendUserMessage(context, savedApiKey, msg)
                            },
                            enabled = !viewModel.isChatBusy && (chatInput.isNotBlank() || viewModel.pendingAttachments.isNotEmpty()),
                            modifier = Modifier
                                .size(50.dp)
                                .background(
                                    color = if (!viewModel.isChatBusy && (chatInput.isNotBlank() || viewModel.pendingAttachments.isNotEmpty())) {
                                        ElectricCyan
                                    } else {
                                        StudioCardElevated
                                    },
                                    shape = CircleShape
                                )
                                .testTag("send_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send message",
                                tint = if (!viewModel.isChatBusy && (chatInput.isNotBlank() || viewModel.pendingAttachments.isNotEmpty())) {
                                    StudioObsidian
                                } else {
                                    Color.Gray
                                }
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(
                    Brush.verticalGradient(
                        listOf(StudioObsidian, Color(0xFF0E162B), StudioObsidian)
                    )
                )
        ) {
            GenerationStatusBanner(
                state = generationState,
                onPlayVideo = { uri ->
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "video/mp4")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try {
                        context.startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(context, "No video player app found on device", Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { viewModel.resetGenerationState() }
            )

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                item(key = "studio_overview") {
                    StudioOverviewCard(
                        styleProfile = viewModel.styleProfile,
                        studioMedia = viewModel.studioMedia,
                        cachedQuestionsCount = viewModel.cachedChatQuestions.size,
                        onQuickPrompt = { prompt ->
                            viewModel.sendUserMessage(context, savedApiKey, prompt)
                        },
                        onRemoveStudioMedia = { id ->
                            viewModel.removeStudioMedia(id)
                        }
                    )
                }

                items(items = messages, key = { it.id }) { msg ->
                    ChatMessageBubble(
                        message = msg,
                        getVideoThumbnail = { uri -> viewModel.getCachedVideoThumbnail(uri) }
                    )
                }

                if (viewModel.isChatBusy) {
                    item(key = "chat_loading") {
                        Surface(
                            color = StudioCardElevated,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, StudioCardBorder)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = ElectricCyan
                                )
                                Text(
                                    text = viewModel.chatStatusText.ifBlank { "Gemini 2.5 Flash thinking..." },
                                    fontSize = 13.sp,
                                    color = ElectricCyan
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
