package com.vaultgram

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/** Phone number, login code and (if set) two-step password. Used by onboarding and Settings. */
@Composable fun TelegramLogin() {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { TgClient.start(c) }
    val step = TgClient.step
    var phone by remember { mutableStateOf("+91") }
    var value by remember(step) { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!TgClient.configured) {
            Text("This build has no Telegram API keys. Add TG_API_ID and TG_API_HASH to local.properties and rebuild.", color = MaterialTheme.colorScheme.error)
            return@Column
        }
        when (step) {
            TgStep.LOADING -> LinearProgressIndicator(Modifier.fillMaxWidth())
            TgStep.PHONE -> {
                LoginField(phone, { phone = it.filter { ch -> ch.isDigit() || ch == '+' } }, "Phone number with country code", KeyboardType.Phone)
                LoginButton("Send code", phone.length >= 8) { TgClient.sendPhone(phone) }
            }
            TgStep.CODE -> {
                Text("Enter the code Telegram sent to $phone. It usually arrives in your Telegram app.", style = MaterialTheme.typography.bodyMedium)
                LoginField(value, { value = it.filter(Char::isDigit) }, "Login code", KeyboardType.Number)
                LoginButton("Verify", value.length >= 4) { TgClient.sendCode(value) }
                TextButton({ TgClient.logOut() }) { Text("Use a different number") }
            }
            TgStep.PASSWORD -> {
                Text("Your account has two-step verification." + if (TgClient.hint.isNotBlank()) " Hint: ${TgClient.hint}" else "", style = MaterialTheme.typography.bodyMedium)
                LoginField(value, { value = it }, "Two-step password", KeyboardType.Password, secret = true)
                LoginButton("Sign in", value.isNotEmpty()) { TgClient.sendPassword(value) }
                TextButton({ TgClient.logOut() }) { Text("Use a different number") }
            }
            TgStep.EMAIL -> {
                Text("Telegram asks for an email address to protect this login.", style = MaterialTheme.typography.bodyMedium)
                LoginField(value, { value = it.trim() }, "Email", KeyboardType.Email)
                LoginButton("Continue", "@" in value) { TgClient.sendEmail(value) }
            }
            TgStep.EMAIL_CODE -> {
                LoginField(value, { value = it.trim() }, "Code from your email", KeyboardType.Text)
                LoginButton("Verify", value.length >= 4) { TgClient.sendEmailCode(value) }
            }
            TgStep.READY -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBubble(Icons.Rounded.CheckCircle, MaterialTheme.colorScheme.primary)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("Signed in", style = MaterialTheme.typography.titleMedium)
                        if (TgClient.account.isNotBlank()) Text(TgClient.account, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (TgClient.storageReady) Text("Files go to your private channel \"Vaultgram Storage\" or the channel you used before.", style = MaterialTheme.typography.bodyMedium)
                else OutlinedButton({ scope.launch(Dispatchers.IO) { TgClient.storageChat() } }, Modifier.fillMaxWidth()) { Text("Set up storage channel") }
                TextButton({ TgClient.logOut() }) { Text("Log out") }
            }
            TgStep.UNSUPPORTED -> Text("Telegram asked for a step this app can't show. Finish setting up your account in the official Telegram app, then try again.")
        }
        if (TgClient.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        TgClient.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable private fun LoginField(value: String, on: (String) -> Unit, label: String, type: KeyboardType, secret: Boolean = false) {
    OutlinedTextField(value, on, Modifier.fillMaxWidth(), singleLine = true, label = { Text(label) }, keyboardOptions = KeyboardOptions(keyboardType = type),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
}

@Composable private fun LoginButton(label: String, valid: Boolean, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().height(50.dp), enabled = valid && !TgClient.busy) { Text(label) }
}
