package com.example.ui

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.model.ChatMessage
import com.example.model.GenerationState
import com.example.model.MediaAttachment
import com.example.model.MediaRole
import com.example.model.MessageSender
import com.example.model.StyleProfile
import com.example.ui.theme.BroadcastGold
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldVerified
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.StudioCardBorder
import com.example.ui.theme.StudioCardElevated
import com.example.ui.theme.StudioNavySurface
import com.example.ui.theme.StudioObsidian

sealed interface ParsedSegment {
    data class PlainText(val text: String) : ParsedSegment
    data class CodeBlock(val language: String, val code: String) : ParsedSegment
    data class QuestionBlock(val label: String, val content: String) : ParsedSegment
}

fun parseChatSegments(fullText: String): List<ParsedSegment> {
    val segments = mutableListOf<ParsedSegment>()
    val codeRegex = Regex("```([a-zA-Z0-9_-]*)\\n([\\s\\S]*?)```")
    var cursor = 0
    val matches = codeRegex.findAll(fullText).toList()
    if (matches.isEmpty()) {
        return splitQuestionBlocks(fullText)
    }
    for (m in matches) {
        if (m.range.first > cursor) {
            segments.addAll(splitQuestionBlocks(fullText.substring(cursor, m.range.first)))
        }
        segments.add(
            ParsedSegment.CodeBlock(
                language = m.groupValues[1].ifBlank { "code" },
                code = m.groupValues[2].trim()
            )
        )
        cursor = m.range.last + 1
    }
    if (cursor < fullText.length) {
        segments.addAll(splitQuestionBlocks(fullText.substring(cursor)))
    }
    return segments
}

private fun splitQuestionBlocks(text: String): List<ParsedSegment> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()

    val qStartRegex = Regex("(?m)^(?:\\*{0,2}\\s*)?(?:Q|प्रश्न)?\\s*(\\d+)[.):\\-]\\s*(.+)$")
    val matches = qStartRegex.findAll(trimmed).toList()
    if (matches.size < 2) {
        return listOf(ParsedSegment.PlainText(trimmed))
    }

    val out = mutableListOf<ParsedSegment>()
    if (matches.first().range.first > 0) {
        val intro = trimmed.substring(0, matches.first().range.first).trim()
        if (intro.isNotEmpty()) out.add(ParsedSegment.PlainText(intro))
    }

    for (i in matches.indices) {
        val start = matches[i].range.first
        val end = if (i + 1 < matches.size) matches[i + 1].range.first else trimmed.length
        val block = trimmed.substring(start, end).trim()
        val num = matches[i].groupValues[1]
        if (block.contains("A)") || block.contains("A.") || block.lines().size >= 3) {
            out.add(ParsedSegment.QuestionBlock(label = "Q$num", content = block))
        } else {
            out.add(ParsedSegment.PlainText(block))
        }
    }
    return out
}

@Composable
fun ApiKeyTopBar(
    apiKeyInput: String,
    isConnected: Boolean,
    onApiKeyChange: (String) -> Unit,
    onClearKey: () -> Unit,
    onConnectSave: () -> Unit
) {
    var showKey by remember { mutableStateOf(false) }

    Surface(
        color = StudioNavySurface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, StudioCardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Brush.linearGradient(listOf(BroadcastGold, ElectricCyan))),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = "GK Studio",
                            tint = StudioObsidian,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "AI GK Video Studio",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "10+ Min Full HD (1920x1080) Generator",
                            fontSize = 11.sp,
                            color = BroadcastGold
                        )
                    }
                }

                if (isConnected) {
                    Surface(
                        color = EmeraldContainer,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, EmeraldVerified.copy(alpha = 0.8f)),
                        modifier = Modifier.testTag("connected_badge")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(EmeraldVerified)
                            )
                            Text(
                                text = "Connected",
                                color = EmeraldVerified,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else {
                    Surface(
                        color = StudioCardElevated,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, StudioCardBorder)
                    ) {
                        Text(
                            text = "Not Connected",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Labeled row: API Key: [ input ] [ Connect / Save ]
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "API Key:",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = BroadcastGold
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = onApiKeyChange,
                    placeholder = {
                        Text(
                            "Paste AQ. or AIza key",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 12.sp
                    ),
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (apiKeyInput.isNotEmpty()) {
                                IconButton(
                                    onClick = onClearKey,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear old API Key",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = { showKey = !showKey },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showKey) "Hide API Key" else "Show API Key",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onConnectSave() }),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = BroadcastGold,
                        unfocusedBorderColor = StudioCardBorder,
                        focusedContainerColor = StudioObsidian,
                        unfocusedContainerColor = StudioObsidian
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("api_key_input")
                )
                Button(
                    onClick = onConnectSave,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isConnected) EmeraldContainer else BroadcastGold,
                        contentColor = if (isConnected) EmeraldVerified else StudioObsidian
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("connect_save_button")
                ) {
                    Text(
                        text = if (isConnected) "Saved" else "Connect",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun StudioOverviewCard(
    styleProfile: StyleProfile?,
    studioMedia: List<MediaAttachment>,
    cachedQuestionsCount: Int,
    onQuickPrompt: (String) -> Unit,
    onRemoveStudioMedia: (String) -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = StudioCardElevated),
        border = BorderStroke(1.dp, StudioCardBorder),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(130.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.img_studio_banner_1796704560094),
                    contentDescription = "GK Quiz Broadcast Studio Banner",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, StudioCardElevated.copy(alpha = 0.96f))
                            )
                        )
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Surface(
                        color = StudioObsidian.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "1920x1080 60fps",
                            fontSize = 10.sp,
                            fontFamily = JetBrainsMonoFamily,
                            color = ElectricCyan,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        color = StudioObsidian.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, BroadcastGold.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "Hindi Female Neural",
                            fontSize = 10.sp,
                            fontFamily = JetBrainsMonoFamily,
                            color = BroadcastGold,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(14.dp)
                ) {
                    Text(
                        text = "AI GK Studio & Reference Cloner",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = Color.White
                    )
                    Text(
                        text = if (styleProfile != null) {
                            "Cloned Style Active • ${styleProfile.timerDurationSeconds}s Timer • Silent Pauses Trimmed"
                        } else {
                            "Fixed Studio Layout • Auto Question Parser • 1-Click Copy"
                        },
                        fontSize = 12.sp,
                        color = BroadcastGold
                    )
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (studioMedia.isNotEmpty()) {
                    Text(
                        text = "Attached Studio Assets (${studioMedia.size}):",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        studioMedia.forEach { item ->
                            InputChip(
                                selected = true,
                                onClick = {},
                                label = {
                                    Text(
                                        "${item.role.label}: ${item.displayName}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 11.sp,
                                        modifier = Modifier.widthIn(max = 180.dp)
                                    )
                                },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove ${item.displayName}",
                                        modifier = Modifier
                                            .size(15.dp)
                                            .clickable { onRemoveStudioMedia(item.id) }
                                    )
                                }
                            )
                        }
                    }
                }

                if (cachedQuestionsCount > 0) {
                    Surface(
                        color = EmeraldContainer,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, EmeraldVerified.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = EmeraldVerified,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Ready: $cachedQuestionsCount GK questions parsed from chat & primed for Full HD video render.",
                                fontSize = 12.sp,
                                color = EmeraldVerified,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Text(
                    text = "Quick Topic Templates:",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SuggestionChip(
                        onClick = { onQuickPrompt("भारतीय इतिहास (Indian History) के 20 रोचक GK सवाल 4 विकल्प के साथ दो") },
                        label = { Text("📜 Indian History Qs", fontSize = 12.sp) }
                    )
                    SuggestionChip(
                        onClick = { onQuickPrompt("सामान्य विज्ञान (General Science) के 20 महत्वपूर्ण GK सवाल 4 विकल्प के साथ दो") },
                        label = { Text("🔬 General Science", fontSize = 12.sp) }
                    )
                    SuggestionChip(
                        onClick = { onQuickPrompt("भारत का भूगोल और नदियाँ पर 15 GK सवाल 4 विकल्प के साथ दो") },
                        label = { Text("🌍 Geography Qs", fontSize = 12.sp) }
                    )
                    SuggestionChip(
                        onClick = { onQuickPrompt("करेंट अफेयर्स 2026 के 15 ताज़ा GK सवाल 4 विकल्प के साथ दो") },
                        label = { Text("🔥 Current Affairs", fontSize = 12.sp) }
                    )
                }
            }
        }
    }
}

@Composable
fun ChatMessageBubble(
    message: ChatMessage,
    getVideoThumbnail: (Uri) -> Bitmap?
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val isUser = message.sender == MessageSender.USER

    fun copyToClipboard(text: String) {
        clipboard.setText(AnnotatedString(text))
        Toast.makeText(context, "Copied to clipboard!", Toast.LENGTH_SHORT).show()
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            color = when {
                message.isError -> MaterialTheme.colorScheme.errorContainer
                isUser -> Color(0xFF1B2A52)
                else -> StudioCardElevated
            },
            border = BorderStroke(
                width = 1.dp,
                color = when {
                    message.isError -> MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
                    isUser -> ElectricCyan.copy(alpha = 0.45f)
                    else -> StudioCardBorder
                }
            ),
            modifier = Modifier.widthIn(max = 360.dp)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isUser) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (message.isError) Icons.Default.ErrorOutline else Icons.Default.SmartToy,
                                contentDescription = null,
                                tint = if (message.isError) MaterialTheme.colorScheme.error else BroadcastGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (message.isError) "API / Studio Error" else "Gemini 2.5 Flash",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (message.isError) MaterialTheme.colorScheme.error else BroadcastGold
                            )
                        }

                        CopyActionPill(
                            label = "Copy All",
                            onClick = { copyToClipboard(message.text) },
                            modifier = Modifier.testTag("copy_ai_response_button")
                        )
                    }
                }

                if (message.attachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        message.attachments.forEach { att ->
                            MediaThumbnailCard(
                                attachment = att,
                                videoThumb = getVideoThumbnail(att.uri),
                                showRole = true
                            )
                        }
                    }
                }

                if (isUser || message.isError) {
                    Text(
                        text = message.text,
                        color = if (message.isError) MaterialTheme.colorScheme.onErrorContainer else Color.White,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    )
                } else {
                    val segments = remember(message.text) { parseChatSegments(message.text) }
                    segments.forEach { seg ->
                        when (seg) {
                            is ParsedSegment.PlainText -> {
                                Text(
                                    text = seg.text,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.sp,
                                    lineHeight = 21.sp
                                )
                            }
                            is ParsedSegment.QuestionBlock -> {
                                Surface(
                                    color = StudioObsidian,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, BroadcastGold.copy(alpha = 0.4f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(BroadcastGold)
                                                )
                                                Text(
                                                    text = "${seg.label} (GK Quiz)",
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = BroadcastGold
                                                )
                                            }
                                            CopyActionPill(
                                                label = "Copy Q",
                                                onClick = { copyToClipboard(seg.content) }
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = seg.content,
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            lineHeight = 21.sp
                                        )
                                    }
                                }
                            }
                            is ParsedSegment.CodeBlock -> {
                                Surface(
                                    color = Color(0xFF060913),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, StudioCardBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = seg.language,
                                                fontFamily = JetBrainsMonoFamily,
                                                fontSize = 11.sp,
                                                color = ElectricCyan
                                            )
                                            CopyActionPill(
                                                label = "Copy Code",
                                                onClick = { copyToClipboard(seg.code) }
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = seg.code,
                                            fontFamily = JetBrainsMonoFamily,
                                            fontSize = 12.sp,
                                            color = Color(0xFFD7E4FF)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CopyActionPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = StudioObsidian.copy(alpha = 0.9f),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.6f)),
        modifier = modifier.minimumInteractiveComponentSize()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ContentCopy,
                contentDescription = "Copy text",
                tint = ElectricCyan,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                color = ElectricCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun MediaThumbnailCard(
    attachment: MediaAttachment,
    videoThumb: Bitmap?,
    showRole: Boolean = true,
    onCycleRole: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onAnalyzeNow: (() -> Unit)? = null
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StudioObsidian,
        border = BorderStroke(1.dp, StudioCardBorder),
        modifier = Modifier.width(130.dp)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(StudioNavySurface),
                contentAlignment = Alignment.Center
            ) {
                when {
                    attachment.mimeType.startsWith("image/") -> {
                        AsyncImage(
                            model = attachment.uri,
                            contentDescription = attachment.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    attachment.mimeType.startsWith("video/") -> {
                        if (videoThumb != null) {
                            Image(
                                bitmap = videoThumb.asImageBitmap(),
                                contentDescription = attachment.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.7f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Video",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    else -> {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = "Audio",
                            tint = BroadcastGold,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                if (attachment.durationMs != null && attachment.durationMs > 0L) {
                    val totalSec = (attachment.durationMs / 1000L).toInt()
                    val label = String.format("%d:%02d", totalSec / 60, totalSec % 60)
                    Surface(
                        color = Color.Black.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                    ) {
                        Text(
                            text = label,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontFamily = JetBrainsMonoFamily,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }

                if (onRemove != null) {
                    Surface(
                        onClick = onRemove,
                        color = Color.Black.copy(alpha = 0.8f),
                        shape = CircleShape,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(24.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove attachment",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = attachment.displayName,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (showRole) {
                Surface(
                    onClick = { onCycleRole?.invoke() },
                    enabled = onCycleRole != null,
                    color = StudioCardElevated,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                ) {
                    Text(
                        text = attachment.role.label,
                        fontSize = 10.sp,
                        color = ElectricCyan,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }

            if (onAnalyzeNow != null && attachment.role == MediaRole.REFERENCE_VIDEO) {
                Surface(
                    onClick = onAnalyzeNow,
                    color = BroadcastGoldDarkCompat,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                ) {
                    Text(
                        text = "Analyze Style",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = BroadcastGold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

private val BroadcastGoldDarkCompat = Color(0xFF332300)

@Composable
fun GenerationStatusBanner(
    state: GenerationState,
    onPlayVideo: (Uri) -> Unit,
    onDismiss: () -> Unit
) {
    when (state) {
        is GenerationState.Progress -> {
            Surface(
                color = StudioCardElevated,
                border = BorderStroke(1.dp, BroadcastGold.copy(alpha = 0.8f)),
                shape = RoundedCornerShape(16.dp),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 3.dp,
                            color = BroadcastGold
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.stepMessage,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = Color.White
                            )
                            if (state.detailMessage.isNotBlank()) {
                                Text(
                                    text = state.detailMessage,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(
                            text = "${(state.progressFraction * 100).toInt()}%",
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = BroadcastGold
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { state.progressFraction.coerceIn(0f, 1f) },
                        color = BroadcastGold,
                        trackColor = StudioObsidian,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                }
            }
        }
        is GenerationState.Success -> {
            Surface(
                color = EmeraldContainer,
                border = BorderStroke(1.dp, EmeraldVerified),
                shape = RoundedCornerShape(16.dp),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "🎉 Full HD Video Ready (${state.durationLabel})",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = EmeraldVerified
                        )
                        IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = EmeraldVerified)
                        }
                    }
                    Text(
                        text = "${state.totalQuestions} Questions • Saved to ${state.displayPath}",
                        fontSize = 12.sp,
                        color = Color.White
                    )
                    Button(
                        onClick = { onPlayVideo(Uri.parse(state.videoUriString)) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldVerified,
                            contentColor = Color.Black
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Play 1920x1080 MP4 Video", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        is GenerationState.Error -> {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Generation Error",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = state.errorMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss")
                    }
                }
            }
        }
        GenerationState.Idle -> {}
    }
}
