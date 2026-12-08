package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.GeminiHelper
import com.example.model.GenerationState
import com.example.model.QuizConfig
import com.example.ui.theme.MyApplicationTheme
import com.example.video.TtsHelper
import com.example.video.VideoMaker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

class QuizViewModel : ViewModel() {
    private val _generationState = MutableStateFlow<GenerationState>(GenerationState.Idle)
    val generationState: StateFlow<GenerationState> = _generationState.asStateFlow()

    fun startGenerating(context: android.content.Context, config: QuizConfig) {
        viewModelScope.launch {
            try {
                _generationState.value = GenerationState.Progress("Fetching AI Questions from Gemini...", 0.1f)
                
                // Step 1: Generate Questions via Gemini
                val quizResponse = GeminiHelper.generateQuizQuestions(
                    context = context,
                    apiKey = config.geminiApiKey,
                    topic = config.topic,
                    count = config.numberOfQuestions
                )

                _generationState.value = GenerationState.Progress("Initializing Text-To-Speech (Hindi)...", 0.3f)
                val ttsHelper = TtsHelper(context)

                _generationState.value = GenerationState.Progress("Rendering Slides & Merging MP4 Video...", 0.5f)
                
                // Step 2 & 3: Render slides and make video
                val videoFile = VideoMaker.generateQuizVideo(
                    context = context,
                    questions = quizResponse.questions,
                    timerSoundFile = config.timerSoundUri?.let { File(it.path ?: "") },
                    ttsHelper = ttsHelper,
                    onProgress = { msg, frac ->
                        _generationState.value = GenerationState.Progress(msg, 0.3f + (frac * 0.7f))
                    }
                )

                ttsHelper.shutdown()
                _generationState.value = GenerationState.Success(videoFile.absolutePath, quizResponse.questions.size)

            } catch (e: Exception) {
                _generationState.value = GenerationState.Error(e.localizedMessage ?: "Unknown error occurred during video generation.")
            }
        }
    }

    fun resetState() {
        _generationState.value = GenerationState.Idle
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MyApplicationTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    QuizAppScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuizAppScreen(viewModel: QuizViewModel = viewModel()) {
    val context = LocalContext.current
    val sharedPrefs = remember { context.getSharedPreferences("QuizPrefs", android.content.Context.MODE_PRIVATE) }

    var topic by remember { mutableStateOf("Indian History & General Knowledge") }
    var numQuestions by remember { mutableStateOf("30") }
    var apiKey by remember { mutableStateOf(sharedPrefs.getString("GEMINI_API_KEY", "") ?: "") }
    var timerUri by remember { mutableStateOf<Uri?>(null) }
    var timerFileName by remember { mutableStateOf("No custom timer sound selected") }

    val generationState by viewModel.generationState.collectAsState()

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            timerUri = uri
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val nameIdx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx != -1) {
                        timerFileName = it.getString(nameIdx)
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("GK Quiz Video Maker (10+ Min)", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surface,
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        )
                    )
                )
        ) {
            when (val state = generationState) {
                is GenerationState.Idle -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text("💡 Fully Automated Video Maker", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    "Generates Full HD (1920x1080) Hindi GK Quiz videos with AI questions, slide graphics, Hindi TTS voiceover, and saves directly to Movies/GKQuizVideos.",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }

                        // API Key Input
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = {
                                apiKey = it
                                sharedPrefs.edit().putString("GEMINI_API_KEY", it).apply()
                            },
                            label = { Text("Gemini API Key (Optional / Built-in)") },
                            leadingIcon = { Icon(Icons.Default.Key, contentDescription = null) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )

                        // Topic Input
                        OutlinedTextField(
                            value = topic,
                            onValueChange = { topic = it },
                            label = { Text("Quiz Topic (e.g., Indian History in Hindi)") },
                            leadingIcon = { Icon(Icons.Default.Topic, contentDescription = null) },
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Number of Questions
                        OutlinedTextField(
                            value = numQuestions,
                            onValueChange = { numQuestions = it },
                            label = { Text("Number of Questions (Default: 30 for 10+ min)") },
                            leadingIcon = { Icon(Icons.Default.FormatListNumbered, contentDescription = null) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )

                        // Timer Sound Picker
                        OutlinedCard(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { audioPickerLauncher.launch("audio/*") }
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.AudioFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(modifier = Modifier.width(16.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Timer Sound (MP3/WAV)", fontWeight = FontWeight.Bold)
                                    Text(timerFileName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Icon(Icons.Default.ChevronRight, contentDescription = null)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Generate Button
                        Button(
                            onClick = {
                                val count = numQuestions.toIntOrNull() ?: 30
                                val config = QuizConfig(
                                    topic = topic,
                                    numberOfQuestions = count,
                                    timerSoundUri = timerUri,
                                    geminiApiKey = apiKey
                                )
                                viewModel.startGenerating(context, config)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(Icons.Default.VideoCall, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Generate Full Video (1920x1080 MP4)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                is GenerationState.Progress -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(
                            progress = { state.progressFraction },
                            modifier = Modifier.size(100.dp),
                            strokeWidth = 8.dp
                        )
                        Spacer(modifier = Modifier.height(32.dp))
                        Text(state.stepMessage, fontWeight = FontWeight.Bold, fontSize = 18.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Spacer(modifier = Modifier.height(16.dp))
                        LinearProgressIndicator(
                            progress = { state.progressFraction },
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                        )
                    }
                }

                is GenerationState.Success -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(96.dp))
                        Spacer(modifier = Modifier.height(24.dp))
                        Text("Video Generated Successfully!", fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Total Questions: ${state.totalQuestions}", style = MaterialTheme.typography.bodyLarge)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("Saved to Movies/GKQuizVideos", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(modifier = Modifier.height(32.dp))

                        Button(
                            onClick = {
                                val file = File(state.videoPath)
                                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, "video/mp4")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                try {
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    Toast.makeText(context, "No video player found", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Play Video")
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        OutlinedButton(
                            onClick = { viewModel.resetState() },
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            Text("Create Another Video")
                        }
                    }
                }

                is GenerationState.Error -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.Error, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(80.dp))
                        Spacer(modifier = Modifier.height(24.dp))
                        Text("Generation Failed", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = MaterialTheme.colorScheme.error)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(state.errorMessage, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Spacer(modifier = Modifier.height(32.dp))

                        Button(
                            onClick = { viewModel.resetState() },
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            Text("Try Again")
                        }
                    }
                }
            }
        }
    }
}
