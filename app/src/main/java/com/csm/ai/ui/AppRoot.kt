package com.csm.ai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val ChatBackground = Color(0xFF101018)
private val ChatCard = Color(0xFF1C1B27)
private val ChatAccent = Color(0xFF7756DE)
private val ChatMuted = Color(0xFFB4B1C2)

@Composable
fun AppRoot(
    vm: AppViewModel,
    overlayEnabled: Boolean,
    accessibilityEnabled: Boolean,
    onAccessibilitySettings: () -> Unit,
    onWebsiteAutoReplyToggle: (Boolean) -> Unit,
    onOverlayToggle: () -> Unit,
    onSignOut: () -> Unit
) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = ChatAccent,
            background = ChatBackground,
            surface = ChatCard,
            onSurface = Color.White
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = ChatBackground) {
            if (!vm.signedIn) {
                LoginScreen(vm)
            } else {
                ChatScreen(
                    vm = vm,
                    overlayEnabled = overlayEnabled,
                    accessibilityEnabled = accessibilityEnabled,
                    onAccessibilitySettings = onAccessibilitySettings,
                    onWebsiteAutoReplyToggle = onWebsiteAutoReplyToggle,
                    onOverlayToggle = onOverlayToggle,
                    onSignOut = onSignOut
                )
            }
        }
    }
}

@Composable
private fun LoginScreen(vm: AppViewModel) {
    var password by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("AI Chat", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(
            "Worker access password দিয়ে sign in করুন।",
            color = ChatMuted,
            fontSize = 15.sp
        )
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            enabled = !vm.signingIn,
            label = { Text("Access password") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                vm.signIn(password)
                password = ""
            },
            enabled = !vm.signingIn && password.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = ChatAccent),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            if (vm.signingIn) {
                CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
            } else {
                Text("Sign in", fontSize = 16.sp)
            }
        }
        vm.status?.let {
            Spacer(Modifier.height(14.dp))
            Text(it, color = Color(0xFFFFB8B8), fontSize = 13.sp)
        }
        Spacer(Modifier.height(22.dp))
        Text("Sign-in diagnostics", color = ChatMuted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Column(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .padding(top = 6.dp)
                .background(ChatCard, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .padding(10.dp)
        ) {
            vm.authDiagnostics.takeLast(8).forEach { line ->
                Text(line, color = ChatMuted, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }
    }
}

@Composable
private fun ChatScreen(
    vm: AppViewModel,
    overlayEnabled: Boolean,
    accessibilityEnabled: Boolean,
    onAccessibilitySettings: () -> Unit,
    onWebsiteAutoReplyToggle: (Boolean) -> Unit,
    onOverlayToggle: () -> Unit,
    onSignOut: () -> Unit
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(vm.messages.size, vm.sending) {
        if (vm.messages.isNotEmpty()) listState.animateScrollToItem(vm.messages.lastIndex)
    }

    Column(Modifier.fillMaxSize().background(ChatBackground)) {
        Row(
            Modifier.fillMaxWidth().background(ChatCard).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("AI Chat", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Worker session active", color = ChatMuted, fontSize = 12.sp)
            }
            TextButton(onClick = onOverlayToggle) {
                Text(if (overlayEnabled) "Floating ON" else "Floating chat", color = ChatAccent)
            }
            TextButton(onClick = onSignOut) {
                Text("Sign out", color = ChatMuted)
            }
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .background(ChatCard, RoundedCornerShape(18.dp))
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Twostrangers.bd Auto Reply",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        if (accessibilityEnabled) "Accessibility service enabled" else "Accessibility permission needed",
                        color = if (accessibilityEnabled) Color(0xFF9DE3B1) else ChatMuted,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = vm.websiteAutoReply,
                    enabled = accessibilityEnabled,
                    onCheckedChange = onWebsiteAutoReplyToggle
                )
            }
            TextButton(
                onClick = onAccessibilitySettings,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (accessibilityEnabled) "Open Accessibility settings" else "Enable Accessibility service",
                    color = ChatAccent
                )
            }
            Text(
                "শুধু Chrome-এ twostrangers.bd খোলা থাকলে নতুন incoming chat-এর reply auto-send হবে। Next চাপবে না। প্রথম reply-তে AI পরিচয় জানাবে।",
                color = ChatMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Text(
                "Website chat text Cloudflare AI-তে পাঠানো হবে।",
                color = ChatMuted,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
            vm.automationStatus?.let {
                Text(
                    it,
                    color = if (vm.websiteAutoReply) Color(0xFF9DE3B1) else Color(0xFFFFB8B8),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 5.dp)
                )
            }
            Text(
                "Automation diagnostics (latest first)",
                color = ChatMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp)
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .padding(top = 4.dp)
                    .background(Color(0xFF12121A), RoundedCornerShape(8.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp)
            ) {
                if (vm.automationDiagnostics.isEmpty()) {
                    Text("Chrome chat page খুললে diagnostic events এখানে দেখা যাবে।", color = ChatMuted, fontSize = 10.sp)
                } else {
                    vm.automationDiagnostics.forEach { line ->
                        Text(line, color = ChatMuted, fontSize = 10.sp, lineHeight = 14.sp)
                    }
                }
            }
        }

        if (vm.messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("কী নিয়ে কথা বলতে চান?", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Text("AI উত্তর দেওয়ার জন্য ইন্টারনেট দরকার।", color = ChatMuted, fontSize = 14.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                itemsIndexed(vm.messages) { _, message ->
                    val isUser = message.first == "user"
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Text(
                            text = message.second,
                            color = Color.White,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            modifier = Modifier
                                .fillMaxWidth(0.86f)
                                .background(
                                    if (isUser) ChatAccent else ChatCard,
                                    RoundedCornerShape(18.dp)
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }

        vm.status?.let { message ->
            Text(
                message,
                color = Color(0xFFFFB8B8),
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)
            )
        }

        Row(
            Modifier.fillMaxWidth().background(ChatCard).padding(10.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                enabled = !vm.sending,
                placeholder = { Text("মেসেজ লিখুন…", color = ChatMuted) },
                shape = RoundedCornerShape(20.dp),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (vm.send(draft)) draft = ""
                }),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.size(8.dp))
            Button(
                onClick = {
                    if (vm.send(draft)) draft = ""
                },
                enabled = !vm.sending && draft.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = ChatAccent),
                modifier = Modifier.height(54.dp)
            ) {
                if (vm.sending) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                } else {
                    Text("Send")
                }
            }
        }
    }
}
