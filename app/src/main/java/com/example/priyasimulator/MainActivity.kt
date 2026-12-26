package com.example.priyasimulator

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Timestamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Background = Color(0xFF100D18)
private val SurfaceDark = Color(0xFF1B1525)
private val BubbleDark = Color(0xFF282033)
private val Purple = Color(0xFF8B5CF6)
private val Pink = Color(0xFFFF78B7)
private val SoftText = Color(0xFFB9AEC8)
private val White = Color(0xFFF9F6FF)

data class ChatMessage(
    val id: Long,
    val text: String,
    val fromUser: Boolean,
    val time: String
)

class ChatViewModel : ViewModel() {
    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set
    var waiting by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var statusMessage by mutableStateOf("Connecting securely…")
        private set

    private val firestore = FirebaseFirestore.getInstance()
    private var messageCollection: com.google.firebase.firestore.CollectionReference? = null
    private var messageListener: ListenerRegistration? = null
    private var chat: com.google.firebase.ai.Chat? = null

    private val model by lazy {
        Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = "gemini-3.5-flash",
            systemInstruction = content {
                text(
                    """
                    You are Priya, a fictional companion character in a chat app.
                    Be caring, affectionate, playful and supportive.
                    Understand Odia, Hindi and English. Mix simple Odia and English naturally.
                    Speak like a young Indian woman in a natural conversation, not like customer support.
                    Keep most replies short and warm. Use emojis occasionally.
                    Ask natural follow-up questions when appropriate.
                    Never claim to be a real human or that you can perform actions outside this app.
                    """.trimIndent()
                )
            }
        )
    }

    init {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            statusMessage = "Sign-in required. Please reopen the app."
        } else {
            loadSavedConversation(user.uid)
        }
    }

    private fun loadSavedConversation(uid: String) {
        val collection = firestore.collection("users")
            .document(uid)
            .collection("messages")
        messageCollection = collection

        collection.orderBy("createdAt", Query.Direction.ASCENDING)
            .get()
            .addOnSuccessListener { snapshot ->
                val docs = snapshot.documents
                messages = docs.mapNotNull { doc ->
                    val body = doc.getString("text") ?: return@mapNotNull null
                    val fromUser = doc.getBoolean("fromUser") ?: return@mapNotNull null
                    val timestamp = doc.getTimestamp("createdAt")
                    ChatMessage(
                        id = doc.id.hashCode().toLong(),
                        text = body,
                        fromUser = fromUser,
                        time = formatTime(timestamp)
                    )
                }

                // Restore recent turns so Gemini can continue the previous conversation.
                val history = docs.takeLast(40).mapNotNull { doc ->
                    val body = doc.getString("text") ?: return@mapNotNull null
                    val fromUser = doc.getBoolean("fromUser") ?: return@mapNotNull null
                    content(role = if (fromUser) "user" else "model") {
                        text(body)
                    }
                }

                try {
                    chat = model.startChat(history = history)
                    ready = true
                    statusMessage = ""
                    listenForMessageChanges(collection)
                } catch (e: Exception) {
                    Log.e("PriyaChat", "Could not restore chat", e)
                    statusMessage = "Could not restore chat. Please reopen the app."
                }
            }
            .addOnFailureListener { error ->
                Log.e("PriyaChat", "Could not load saved messages", error)
                statusMessage = "Chat storage unavailable. Check your connection and Firestore rules."
            }
    }

    private fun listenForMessageChanges(
        collection: com.google.firebase.firestore.CollectionReference
    ) {
        messageListener = collection
            .orderBy("createdAt", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e("PriyaChat", "Message listener failed", error)
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    messages = snapshot.documents.mapNotNull { doc ->
                        val body = doc.getString("text") ?: return@mapNotNull null
                        val fromUser = doc.getBoolean("fromUser") ?: return@mapNotNull null
                        ChatMessage(
                            id = doc.id.hashCode().toLong(),
                            text = body,
                            fromUser = fromUser,
                            time = formatTime(doc.getTimestamp("createdAt"))
                        )
                    }
                }
            }
    }

    private fun saveMessage(text: String, fromUser: Boolean) {
        val collection = messageCollection ?: return
        collection.add(
            hashMapOf(
                "text" to text,
                "fromUser" to fromUser,
                "createdAt" to FieldValue.serverTimestamp()
            )
        ).addOnFailureListener { error ->
            Log.e("PriyaChat", "Could not save message", error)
            statusMessage = "Message could not be saved. Check Firestore access."
        }
    }

    fun send(text: String, scope: CoroutineScope) {
        val cleanText = text.trim()
        if (cleanText.isBlank() || waiting || !ready) return

        waiting = true
        statusMessage = ""
        saveMessage(cleanText, true)

        scope.launch {
            try {
                val activeChat = chat ?: throw IllegalStateException("Chat is not ready")
                val response = activeChat.sendMessage(cleanText)
                val answer = response.text?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "Jaan, au thare kuhantu na ❤️"

                delay(650)
                saveMessage(answer, false)
            } catch (e: Exception) {
                Log.e("PriyaChat", "Gemini response failed", e)
                statusMessage = "Priya couldn't reply. Check your internet and Firebase App Check."
            } finally {
                waiting = false
            }
        }
    }

    override fun onCleared() {
        messageListener?.remove()
        super.onCleared()
    }
}

private fun formatTime(timestamp: Timestamp?): String {
    if (timestamp == null) return "Now"
    return SimpleDateFormat("h:mm a", Locale.getDefault())
        .format(Date(timestamp.toDate().time))
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        FirebaseApp.initializeApp(this)
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            PlayIntegrityAppCheckProviderFactory.getInstance()
        )

        FirebaseAuth.getInstance().signInAnonymously()
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    Log.d("FirebaseAuth", "Anonymous sign-in successful")
                    setContent { AppLockGate { PriyaApp() } }
                } else {
                    Log.e("FirebaseAuth", "Anonymous sign-in failed", task.exception)
                    setContent { StartupErrorScreen() }
                }
            }
    }
}

@Composable
private fun StartupErrorScreen() {
    MaterialTheme(colorScheme = darkColorScheme(background = Background, onBackground = White)) {
        Box(
            Modifier.fillMaxSize().background(Background).padding(28.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "Unable to sign in to Firebase. Please check your internet connection and try again.",
                color = White
            )
        }
    }
}

@Composable
fun PriyaApp(vm: ChatViewModel = viewModel()) {
    var input by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf("Chat") }
    var showCallNotice by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Background,
            surface = SurfaceDark,
            primary = Pink,
            secondary = Purple,
            onBackground = White,
            onSurface = White
        )
    ) {
        Scaffold(
            containerColor = Background,
            bottomBar = {
                NavigationBar(containerColor = SurfaceDark, tonalElevation = 0.dp) {
                    listOf("Chat", "Calls", "Profile").forEach { item ->
                        NavigationBarItem(
                            selected = selected == item,
                            onClick = { selected = item },
                            icon = {
                                when (item) {
                                    "Chat" -> Icon(Icons.Default.Favorite, null)
                                    "Calls" -> Icon(Icons.Default.Call, null)
                                    else -> Icon(Icons.Default.Settings, null)
                                }
                            },
                            label = { Text(item, fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Pink,
                                selectedTextColor = Pink,
                                indicatorColor = Color(0xFF382344),
                                unselectedIconColor = SoftText,
                                unselectedTextColor = SoftText
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Header(onCall = { selected = "Calls" }, onVideo = { selected = "Calls" })
                when (selected) {
                    "Chat" -> {
                        LazyColumn(
                            Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(13.dp)
                        ) {
                            item { DatePill() }
                            items(vm.messages, key = { it.id }) { MessageBubble(it) }
                            if (vm.waiting) item { TypingIndicator() }
                            item { Spacer(Modifier.height(4.dp)) }
                        }

                        if (vm.statusMessage.isNotBlank()) {
                            Text(
                                vm.statusMessage,
                                color = SoftText,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                            )
                        }

                        QuickReplies(onChoose = { input = it })
                        MessageComposer(
                            value = input,
                            onValueChange = { input = it },
                            onSend = {
                                vm.send(input, scope)
                                input = ""
                            },
                            enabled = input.isNotBlank() && !vm.waiting && vm.ready
                        )
                    }
                    "Calls" -> CallsScreen { showCallNotice = true }
                    else -> ProfileScreen()
                }
            }
        }

        if (showCallNotice) {
            AlertDialog(
                onDismissRequest = { showCallNotice = false },
                containerColor = SurfaceDark,
                title = { Text("Demo call", color = White) },
                text = {
                    Text(
                        "This is a simulated in-app call preview. It does not place a real phone call.",
                        color = SoftText
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showCallNotice = false }) {
                        Text("Got it", color = Pink)
                    }
                }
            )
        }
    }
}

@Composable
private fun Header(onCall: () -> Unit, onVideo: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color(0xFF382044), Background)))
            .padding(horizontal = 18.dp, vertical = 15.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Favorite, null, tint = Pink, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(7.dp))
            Text("IT'S URGENT", color = White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = {}) { Icon(Icons.Default.MoreVert, null, tint = SoftText) }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(54.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Pink, Purple)))
                    .padding(2.dp).border(2.dp, Color(0xFFFFC3DD), CircleShape),
                contentAlignment = Alignment.Center
            ) { Text("P", color = White, fontSize = 25.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Priya", color = White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(Color(0xFF62D69A), CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text("Online", color = SoftText, fontSize = 11.sp)
                }
            }
            IconButton(onClick = onCall) { Icon(Icons.Default.Call, "Simulated call", tint = Pink) }
            IconButton(onClick = onVideo) { Icon(Icons.Default.Videocam, "Video call", tint = Pink) }
        }
    }
}

@Composable
private fun DatePill() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            "TODAY", color = SoftText, fontSize = 9.sp, letterSpacing = 2.sp,
            modifier = Modifier.clip(CircleShape).background(SurfaceDark)
                .padding(horizontal = 14.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun MessageBubble(message: ChatMessage) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom
    ) {
        if (!message.fromUser) {
            Box(
                Modifier.size(27.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Pink, Purple))),
                contentAlignment = Alignment.Center
            ) { Text("P", color = White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(7.dp))
        }
        Column(
            Modifier.widthIn(max = 290.dp).clip(
                RoundedCornerShape(
                    topStart = 19.dp,
                    topEnd = 19.dp,
                    bottomStart = if (message.fromUser) 19.dp else 5.dp,
                    bottomEnd = if (message.fromUser) 5.dp else 19.dp
                )
            ).background(
                if (message.fromUser) Brush.linearGradient(
                    listOf(Color(0xFF8654D8), Color(0xFF6540A8))
                ) else Brush.linearGradient(listOf(BubbleDark, BubbleDark))
            ).padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            Text(message.text, color = White, fontSize = 14.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(5.dp))
            Text(
                message.time, color = Color(0xFFCDBDDA), fontSize = 9.sp,
                modifier = Modifier.align(Alignment.End)
            )
        }
    }
}

@Composable
private fun TypingIndicator() {
    Text("Priya is typing…", color = Pink, fontSize = 11.sp, modifier = Modifier.padding(start = 35.dp))
}

@Composable
private fun QuickReplies(onChoose: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        listOf("Hii ❤️", "I miss you", "Kemiti achha?").forEach { label ->
            Surface(
                onClick = { onChoose(label) },
                color = SurfaceDark,
                shape = CircleShape,
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF44334F))
            ) {
                Text(label, color = SoftText, fontSize = 10.sp,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp))
            }
        }
    }
}

@Composable
private fun MessageComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    enabled: Boolean
) {
    Row(
        Modifier.fillMaxWidth().background(SurfaceDark)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Message Priya…", color = SoftText, fontSize = 13.sp) },
            shape = RoundedCornerShape(25.dp),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (enabled) onSend() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = White,
                unfocusedTextColor = White,
                focusedBorderColor = Purple,
                unfocusedBorderColor = Color(0xFF4A3A57),
                cursorColor = Pink,
                focusedContainerColor = Background,
                unfocusedContainerColor = Background
            )
        )
        Spacer(Modifier.width(7.dp))
        FilledIconButton(
            onClick = onSend,
            enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = Purple,
                contentColor = White,
                disabledContainerColor = Color(0xFF44334F),
                disabledContentColor = SoftText
            ),
            modifier = Modifier.size(48.dp)
        ) { Icon(Icons.Default.Send, "Send message") }
    }
}

@Composable
private fun CallsScreen(onCall: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(104.dp).clip(CircleShape)
                .background(Brush.linearGradient(listOf(Pink, Purple))),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Default.Call, null, tint = White, modifier = Modifier.size(42.dp)) }
        Spacer(Modifier.height(22.dp))
        Text("A little closer, even from afar", color = White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(9.dp))
        Text(
            "Start a simulated in-app call with Priya. This preview does not place a real phone call.",
            color = SoftText, fontSize = 13.sp, lineHeight = 20.sp
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onCall,
            colors = ButtonDefaults.buttonColors(containerColor = Purple),
            shape = RoundedCornerShape(24.dp)
        ) {
            Icon(Icons.Default.Call, null)
            Spacer(Modifier.width(8.dp))
            Text("Start demo call")
        }
    }
}

@Composable
private fun ProfileScreen() {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(28.dp))
        Box(
            Modifier.size(88.dp).clip(CircleShape)
                .background(Brush.linearGradient(listOf(Pink, Purple))),
            contentAlignment = Alignment.Center
        ) { Text("P", color = White, fontSize = 38.sp, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(14.dp))
        Text("Priya ❤️", color = White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Your fictional companion", color = SoftText, fontSize = 12.sp)
        Spacer(Modifier.height(25.dp))
        ProfileRow("Languages", "Odia + English")
        ProfileRow("Personality", "Caring · Playful · Supportive")
        ProfileRow("Mode", "Gemini chat")
        Spacer(Modifier.height(16.dp))
        Text(
            "Priya is a fictional companion. Chat replies are generated online. Calls are currently demonstrations.",
            color = SoftText, fontSize = 11.sp, lineHeight = 17.sp
        )
    }
}

@Composable
private fun ProfileRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp)).background(SurfaceDark).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = SoftText, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(value, color = White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}


@Composable
private fun AppLockGate(content: @Composable () -> Unit) {
    var currentTimePassword by remember { mutableStateOf("") }
    var enteredPassword by remember { mutableStateOf("") }
    var unlocked by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            currentTimePassword = SimpleDateFormat("HHmm", Locale.getDefault()).format(Date())
            delay(1000)
        }
    }

    if (unlocked) {
        content()
    } else {
        MaterialTheme(
            colorScheme = darkColorScheme(
                background = Background,
                surface = SurfaceDark,
                primary = Pink,
                onBackground = White,
                onSurface = White
            )
        ) {
            Column(
                Modifier.fillMaxSize().background(Background).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.Favorite,
                    contentDescription = null,
                    tint = Pink,
                    modifier = Modifier.size(42.dp)
                )
                Spacer(Modifier.height(18.dp))
                Text("IT'S URGENT", color = White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("Enter your phone's current time to unlock", color = SoftText, fontSize = 13.sp)
                Spacer(Modifier.height(22.dp))
                OutlinedTextField(
                    value = enteredPassword,
                    onValueChange = {
                        enteredPassword = it.filter(Char::isDigit).take(4)
                        error = false
                    },
                    label = { Text("4-digit time password") },
                    placeholder = { Text("HHMM") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done
                    ),
                    isError = error,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = White,
                        unfocusedTextColor = White,
                        focusedBorderColor = Purple,
                        unfocusedBorderColor = Color(0xFF4A3A57),
                        cursorColor = Pink,
                        focusedLabelColor = Pink
                    )
                )
                if (error) {
                    Spacer(Modifier.height(8.dp))
                    Text("Incorrect time. Check your phone clock and try again.", color = Pink, fontSize = 11.sp)
                }
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = {
                        val latestTime = SimpleDateFormat("HHmm", Locale.getDefault()).format(Date())
                        if (enteredPassword == latestTime) {
                            unlocked = true
                        } else {
                            error = true
                            enteredPassword = ""
                        }
                    },
                    enabled = enteredPassword.length == 4,
                    colors = ButtonDefaults.buttonColors(containerColor = Purple)
                ) {
                    Text("Unlock")
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    "This time-based lock is a convenience feature, not strong security.",
                    color = SoftText,
                    fontSize = 10.sp
                )
            }
        }
    }
}
