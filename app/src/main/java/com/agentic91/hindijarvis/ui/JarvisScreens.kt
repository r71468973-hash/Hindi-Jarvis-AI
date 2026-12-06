package com.agentic91.hindijarvis.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agentic91.hindijarvis.data.ChatMessage
import com.agentic91.hindijarvis.data.Role
import com.agentic91.hindijarvis.data.SettingsStore
import com.agentic91.hindijarvis.voice.SpeechMode
import com.agentic91.hindijarvis.ui.components.VoiceOrb
import com.agentic91.hindijarvis.ui.theme.JarvisColors
import com.agentic91.hindijarvis.viewmodel.BackendState
import com.agentic91.hindijarvis.viewmodel.JarvisUiState
import com.agentic91.hindijarvis.viewmodel.JarvisViewModel
import com.agentic91.hindijarvis.AppLanguage

/** Top-level navigation between the voice/chat HUD and the settings screen. */
@Composable
fun JarvisRoot(viewModel: JarvisViewModel = viewModel()) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    if (showSettings) {
        BackHandler { showSettings = false }
        SettingsScreen(viewModel = viewModel, onBack = { showSettings = false })
    } else {
        HomeScreen(viewModel = viewModel, onOpenSettings = { showSettings = true })
    }
}

@Composable
fun HomeScreen(viewModel: JarvisViewModel, onOpenSettings: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val lang = state.language
    var input by rememberSaveable { mutableStateOf("") }
    var permissionPermanentlyDenied by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.setMicGranted(hasMicPermission(context))
    }

    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.setMicGranted(granted)
        if (granted) {
            viewModel.startListening()
        } else {
            val activity = context.findActivity()
            permissionPermanentlyDenied =
                activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(
                    activity, android.Manifest.permission.RECORD_AUDIO
                )
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun sendText() {
        val text = input.trim()
        if (text.isNotEmpty()) {
            viewModel.submitText(text)
            input = ""
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisColors.Background)
            .systemBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp)
    ) {
        HeaderBar(state = state, onToggleLanguage = {
            viewModel.setLanguage(if (lang == AppLanguage.HINDI) AppLanguage.ENGLISH else AppLanguage.HINDI)
        }, onClear = viewModel::clearChat, onSettings = onOpenSettings)

        Spacer(Modifier.height(4.dp))

        ConnectionBar(state = state)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp),
            contentAlignment = Alignment.Center
        ) {
            VoiceOrb(
                level = state.level,
                listening = state.listening,
                busy = state.speaking || state.thinking,
                modifier = Modifier.size(180.dp)
            )
        }

        StatusLine(state = state)

        state.notice?.let { notice ->
            NoticeCard(text = notice, onDismiss = viewModel::dismissNotice)
        }

        if (!state.micGranted) {
            PermissionCard(
                lang = lang,
                permanentlyDenied = permissionPermanentlyDenied,
                onRequest = { permissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO) },
                onOpenAppSettings = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        )
                    )
                }
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(messages, key = { it.id }) { message ->
                ChatBubble(message)
            }
        }

        InputBar(
            input = input,
            onInputChange = { input = it },
            listening = state.listening,
            partial = state.partial,
            onSend = ::sendText,
            onMic = {
                if (state.micGranted) {
                    viewModel.onMicPressed()
                } else {
                    permissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                }
            }
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun HeaderBar(
    state: JarvisUiState,
    onToggleLanguage: () -> Unit,
    onClear: () -> Unit,
    onSettings: () -> Unit
) {
    val lang = state.language
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "HINDI JARVIS AI",
                color = JarvisColors.PrimaryGlow,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                letterSpacing = 2.sp
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color = if (state.online) JarvisColors.Online else JarvisColors.Offline)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (state.online) lang.t("ऑनलाइन", "ONLINE") else lang.t("ऑफलाइन", "OFFLINE"),
                    color = JarvisColors.TextDim,
                    fontSize = 11.sp
                )
            }
        }
        TextButton(onClick = onToggleLanguage) {
            Text(text = if (lang == AppLanguage.HINDI) "EN" else "हिं", color = JarvisColors.Primary)
        }
        IconButton(onClick = onClear) {
            Icon(Icons.Filled.Delete, contentDescription = lang.t("चैट साफ़ करें", "Clear chat"), tint = JarvisColors.TextDim)
        }
        IconButton(onClick = onSettings) {
            Icon(Icons.Filled.Settings, contentDescription = lang.t("सेटिंग्स", "Settings"), tint = JarvisColors.Primary)
        }
    }
}

/** Backend connection state and the selected model, shown above the voice orb. */
@Composable
private fun ConnectionBar(state: JarvisUiState) {
    val lang = state.language
    val (label, color) = when (state.backendState) {
        BackendState.CONNECTED -> lang.t("सर्वर जुड़ा है", "Backend connected") to JarvisColors.Online
        BackendState.CHECKING -> lang.t("जाँच रहा हूँ...", "Checking...") to JarvisColors.PrimaryGlow
        BackendState.FAILED -> lang.t("सर्वर से कनेक्ट नहीं", "Backend not reachable") to JarvisColors.Error
        BackendState.UNKNOWN -> lang.t("सर्वर स्थिति अज्ञात", "Backend status unknown") to JarvisColors.TextDim
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(color = color)
        Spacer(Modifier.width(6.dp))
        Text(text = label, color = color, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(
            text = "${lang.t("मॉडल", "Model")}: ${state.model}",
            color = JarvisColors.PrimaryGlow,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ConnectionStatusText(state: JarvisUiState) {
    if (state.backendMessage.isBlank()) return
    val color = if (state.backendState == BackendState.FAILED) JarvisColors.Error else JarvisColors.Online
    Text(text = state.backendMessage, color = color, fontSize = 13.sp)
}

@Composable
private fun StatusDot(color: Color) {
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
private fun StatusLine(state: JarvisUiState) {
    val lang = state.language
    val text = when {
        state.listening -> lang.t("सुन रहा हूँ...", "Listening...")
        state.thinking -> lang.t("सोच रहा हूँ...", "Thinking...")
        state.speaking -> lang.t("बोल रहा हूँ...", "Speaking...")
        else -> lang.t("तैयार है", "Ready")
    }
    val color = when {
        state.listening -> JarvisColors.Accent
        state.thinking || state.speaking -> JarvisColors.PrimaryGlow
        else -> JarvisColors.TextDim
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = text, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        if (state.partial.isNotBlank()) {
            Text(
                text = state.partial,
                color = JarvisColors.Text,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun NoticeCard(text: String, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = JarvisColors.SurfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = text, color = JarvisColors.Offline, fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("OK", color = JarvisColors.Primary) }
        }
    }
}

@Composable
private fun PermissionCard(
    lang: AppLanguage,
    permanentlyDenied: Boolean,
    onRequest: () -> Unit,
    onOpenAppSettings: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = JarvisColors.SurfaceVariant),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = lang.t(
                    "वॉइस कमांड के लिए माइक्रोफ़ोन की अनुमति चाहिए। आवाज़ केवल तब सुनी जाती है जब आप माइक दबाते हैं।",
                    "Microphone permission is needed for voice commands. Audio is only captured while you press the mic."
                ),
                color = JarvisColors.Text,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            if (permanentlyDenied) {
                Button(
                    onClick = onOpenAppSettings,
                    colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.Dim)
                ) {
                    Text(lang.t("ऐप सेटिंग्स खोलें", "Open app settings"))
                }
            } else {
                Button(
                    onClick = onRequest,
                    colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.Dim)
                ) {
                    Text(lang.t("अनुमति दें", "Grant permission"))
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(message: ChatMessage) {
    val isUser = message.role == Role.USER
    val isError = message.role == Role.ERROR
    val background = when {
        isUser -> JarvisColors.Dim.copy(alpha = 0.55f)
        isError -> Color(0x33FF5C6C)
        else -> JarvisColors.Surface
    }
    val borderColor = when {
        isUser -> JarvisColors.Primary.copy(alpha = 0.6f)
        isError -> JarvisColors.Error.copy(alpha = 0.7f)
        else -> JarvisColors.PrimaryGlow.copy(alpha = 0.35f)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.85f)
                .clip(RoundedCornerShape(14.dp))
                .background(background)
                .border(1.dp, borderColor, RoundedCornerShape(14.dp))
                .padding(12.dp)
        ) {
            Text(
                text = message.text,
                color = if (isError) JarvisColors.Error else JarvisColors.Text,
                fontSize = 15.sp
            )
        }
    }
}

@Composable
private fun InputBar(
    input: String,
    onInputChange: (String) -> Unit,
    listening: Boolean,
    partial: String,
    onSend: () -> Unit,
    onMic: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = onInputChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Type a command / कमांड लिखें", color = JarvisColors.TextDim) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = JarvisColors.Primary,
                unfocusedBorderColor = JarvisColors.Dim,
                focusedTextColor = JarvisColors.Text,
                unfocusedTextColor = JarvisColors.Text,
                cursorColor = JarvisColors.PrimaryGlow
            ),
            shape = RoundedCornerShape(24.dp)
        )
        Spacer(Modifier.width(6.dp))
        IconButton(onClick = onSend, enabled = input.isNotBlank()) {
            Icon(
                Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send",
                tint = if (input.isNotBlank()) JarvisColors.Primary else JarvisColors.Dim
            )
        }
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(if (listening) JarvisColors.Accent.copy(alpha = 0.25f) else JarvisColors.Dim.copy(alpha = 0.4f))
                .border(2.dp, if (listening) JarvisColors.Accent else JarvisColors.Primary, CircleShape)
                .clickable(onClick = onMic),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (listening) Icons.Filled.Stop else Icons.Filled.Mic,
                contentDescription = if (listening) "Stop listening" else "Start listening",
                tint = JarvisColors.PrimaryGlow
            )
        }
    }
}

@Composable
fun SettingsScreen(viewModel: JarvisViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lang = state.language
    var url by rememberSaveable { mutableStateOf(state.backendUrl) }
    var model by rememberSaveable { mutableStateOf(state.model) }
    var token by rememberSaveable { mutableStateOf(state.clientToken) }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisColors.Background)
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = lang.t("वापस", "Back"), tint = JarvisColors.Primary)
            }
            Text(
                text = lang.t("सेटिंग्स", "Settings"),
                color = JarvisColors.PrimaryGlow,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp
            )
        }

        StatusInfoCard(lang = lang, state = state)

        Text(lang.t("भाषा", "Language"), color = JarvisColors.TextDim, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JarvisFilterChip(
                selected = lang == AppLanguage.HINDI,
                onClick = { viewModel.setLanguage(AppLanguage.HINDI) },
                label = "हिंदी"
            )
            JarvisFilterChip(
                selected = lang == AppLanguage.ENGLISH,
                onClick = { viewModel.setLanguage(AppLanguage.ENGLISH) },
                label = "English"
            )
        }

        Text(
            text = lang.t(
                "AI बैकएंड (केवल HTTPS)। OpenAI या अन्य कोई भी API key यहाँ न डालें। Key आपके बैकएंड सर्वर पर रहती है। ",
                "AI backend (HTTPS only). Never enter a provider API key here. Keys stay on your backend server."
            ),
            color = JarvisColors.TextDim,
            fontSize = 12.sp
        )

        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Backend URL (https://...)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors()
        )
        Text(lang.t("AI मॉडल", "AI model"), color = JarvisColors.TextDim, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.availableModels.forEach { option ->
                JarvisFilterChip(
                    selected = model == option,
                    onClick = {
                        model = option
                        viewModel.setModel(option)
                    },
                    label = option
                )
            }
        }
        Text(lang.t("आवाज़ (Speech)", "Voice (speech)"), color = JarvisColors.TextDim, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JarvisFilterChip(
                selected = state.speechEngine == SettingsStore.SPEECH_FISH,
                onClick = { viewModel.setSpeechEngine(SettingsStore.SPEECH_FISH) },
                label = "Fish Audio"
            )
            JarvisFilterChip(
                selected = state.speechEngine == SettingsStore.SPEECH_DEVICE,
                onClick = { viewModel.setSpeechEngine(SettingsStore.SPEECH_DEVICE) },
                label = lang.t("डिवाइस", "Device")
            )
        }
        if (state.speechEngine == SettingsStore.SPEECH_FISH) {
            if (state.voices.isEmpty()) {
                Text(
                    text = lang.t(
                        "सर्वर पर आवाज़ सेट नहीं है। डिवाइस आवाज़ इस्तेमाल होगी।",
                        "No voice is set on the server. The device voice will be used."
                    ),
                    color = JarvisColors.TextDim,
                    fontSize = 12.sp
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.voices.forEachIndexed { index, id ->
                        JarvisFilterChip(
                            selected = state.voiceId == id || (state.voiceId.isEmpty() && index == 0),
                            onClick = { viewModel.setVoice(id) },
                            label = "Voice ${index + 1}"
                        )
                    }
                }
            }
        }

        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text(lang.t("बैकएंड एक्सेस टोकन (वैकल्पिक)", "Backend access token (optional)")) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
            colors = settingsFieldColors()
        )

        error?.let { Text(it, color = JarvisColors.Error, fontSize = 13.sp) }
        if (saved) Text(lang.t("सेव हो गया।", "Saved."), color = JarvisColors.Online, fontSize = 13.sp)

        Button(
            onClick = {
                error = viewModel.saveSettings(url, model, token)
                saved = error == null
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.Primary, contentColor = JarvisColors.Background)
        ) {
            Text(lang.t("सेव करें", "Save"))
        }

        Button(
            onClick = viewModel::testConnection,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.Dim)
        ) {
            Text(lang.t("कनेक्शन जाँचें", "Test connection"))
        }
        ConnectionStatusText(state = state)

        TextButton(
            onClick = viewModel::clearChat,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(lang.t("चैट इतिहास साफ़ करें", "Clear chat history"), color = JarvisColors.TextDim)
        }
    }
}

@Composable
private fun StatusInfoCard(lang: AppLanguage, state: JarvisUiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = JarvisColors.Surface),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            InfoRow(lang.t("इंटरनेट", "Internet"), if (state.online) lang.t("ऑनलाइन", "Online") else lang.t("ऑफलाइन", "Offline"))
            InfoRow(
                lang.t("स्पीच पहचान", "Speech recognition"),
                if (state.speechAvailable) lang.t("उपलब्ध", "Available") else lang.t("उपलब्ध नहीं", "Not available")
            )
            InfoRow(
                lang.t("स्पीच मोड", "Speech mode"),
                if (state.speechMode == SpeechMode.OFFLINE) "OFFLINE" else "ONLINE"
            )
            InfoRow(
                lang.t("माइक्रोफ़ोन अनुमति", "Microphone permission"),
                if (state.micGranted) lang.t("दी गई", "Granted") else lang.t("नहीं दी गई", "Not granted")
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = JarvisColors.TextDim, fontSize = 13.sp)
        Text(value, color = JarvisColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun JarvisFilterChip(selected: Boolean, onClick: () -> Unit, label: String) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
            selectedContainerColor = JarvisColors.Dim,
            selectedLabelColor = JarvisColors.PrimaryGlow,
            containerColor = JarvisColors.Surface,
            labelColor = JarvisColors.TextDim
        )
    )
}

@Composable
private fun settingsFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = JarvisColors.Primary,
    unfocusedBorderColor = JarvisColors.Dim,
    focusedTextColor = JarvisColors.Text,
    unfocusedTextColor = JarvisColors.Text,
    focusedLabelColor = JarvisColors.PrimaryGlow,
    unfocusedLabelColor = JarvisColors.TextDim,
    cursorColor = JarvisColors.PrimaryGlow
)

private fun hasMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
