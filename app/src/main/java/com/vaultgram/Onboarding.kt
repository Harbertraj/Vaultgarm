package com.vaultgram

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.Coil
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

import android.provider.Settings
import org.json.JSONArray
import java.io.File

@Composable fun Onboarding(onDone: () -> Unit) {
    val c = LocalContext.current; val p = remember { Prefs(c) }
    var step by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(hasAllFiles(c)) }
    var auto by remember { mutableStateOf(true) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = hasAllFiles(c) }
    LaunchedEffect(step, granted) { while (step == 2 && !granted) { delay(1000); granted = hasAllFiles(c) } }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            repeat(4) { i -> Box(Modifier.height(5.dp).weight(1f).clip(RoundedCornerShape(3.dp)).background(if (i <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)) }
        }
        when (step) {
            0 -> {
                HeroCard(inset = 0.dp) {
                    Icon(Icons.Rounded.Cloud, null, Modifier.size(56.dp))
                    Spacer(Modifier.height(20.dp))
                    Text("Vaultgram", style = MaterialTheme.typography.displaySmall)
                    Text("A full file manager for your phone, backed by a private Telegram cloud that you own.", style = MaterialTheme.typography.titleMedium)
                }
                listOf(
                    Icons.Rounded.FolderOpen to "Browse every folder with tabs, search, archives and an editor",
                    Icons.Rounded.CloudUpload to "Back up photos, videos and any file to your Telegram channel, any size",
                    Icons.Rounded.Shield to "Encrypt before upload so Telegram only sees unreadable data",
                    Icons.Rounded.Lock to "Private Vault, recycle bin, duplicate finder, Wi-Fi sharing and more"
                ).forEach { (ic, line) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBubble(ic, MaterialTheme.colorScheme.primary)
                        Text(line, Modifier.padding(start = 14.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button({ step = 1 }, Modifier.fillMaxWidth().height(52.dp)) { Text("Get started") }
            }
            1 -> {
                Text("Log in to Telegram", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Sign in with your own account. Vaultgram creates a private channel for your files that only you can open.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                TelegramLogin()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ step = 2 }) { Text("Skip for now") }
                    Spacer(Modifier.weight(1f))
                    Button({ step = 2 }, enabled = TgClient.step == TgStep.READY) { Text("Next") }
                }
            }
            2 -> {
                IconBubble(Icons.Rounded.FolderOpen, MaterialTheme.colorScheme.primary, 80.dp)
                Text("Access to your files", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("The file manager needs access to all files to browse, copy, move and delete in any folder. Nothing leaves your phone unless you back it up.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (granted) Text("Access granted.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                else Button({
                    if (Build.VERSION.SDK_INT >= 30) { try { c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}"))) } catch (_: Exception) { c.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                    else ask.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
                }, Modifier.fillMaxWidth()) { Text("Allow access") }
                Row {
                    TextButton({ step = 3 }) { Text(if (granted) "" else "Skip for now") }
                    Spacer(Modifier.weight(1f))
                    Button({ step = 3 }, enabled = granted) { Text("Next") }
                }
            }
            else -> {
                IconBubble(Icons.Rounded.CheckCircle, MaterialTheme.colorScheme.primary, 80.dp)
                Text("You're all set", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(if (TgClient.step == TgStep.READY) "Telegram cloud is connected." else "You can connect Telegram later in Settings.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Back up new photos and videos automatically", Modifier.weight(1f)); Switch(auto, { auto = it }) }
                Button({ if (auto && TgClient.step == TgStep.READY) { p.sp.edit().putBoolean("auto", true).apply(); autoBackup(c, true) }; onDone() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Open Vaultgram") }
            }
        }
    }
}
