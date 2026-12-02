package com.arin.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.arin.builder.ApkInstaller
import com.arin.builder.DownloadsExport
import kotlinx.coroutines.launch

/**
 * The card under a built APK. The APK is staged in Arin's own storage; nothing is written to the public Download folder
 * until the owner taps "Save to Phone (Downloads)". Then the saved path is shown with a one-tap "Install APK".
 * "Test in Virtual Master" tests the staged APK on the Virtual Master VM (when it's running and reachable by adb).
 */
@Composable
fun ApkCard(path: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val apk = remember(path) { java.io.File(path) }
    val exists = remember(path) { apk.isFile && apk.length() > 0 }
    var saved by remember(path) { mutableStateOf(DownloadsExport.savedCopy(apk)) }
    var saving by remember(path) { mutableStateOf(false) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    val test = com.arin.terminal.TestTarget.vmTests[path]
    fun gone() = android.widget.Toast.makeText(context,
        "That APK was cleaned up — rebuild it to get a fresh copy.", android.widget.Toast.LENGTH_LONG).show()

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("📦 " + if (exists) DownloadsExport.describe(apk) else apk.name, style = MaterialTheme.typography.titleSmall)
            val s = saved
            if (s == null) {
                Text(if (exists) "Built and signed — kept inside Arin, not in your Download folder yet." else "This APK is no longer on the phone.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(
                    enabled = exists && !saving,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        saving = true; error = null
                        scope.launch {
                            DownloadsExport.saveApkResult(context, apk)
                                .onSuccess { r ->
                                    saved = r
                                    com.arin.terminal.DeviceTest.lastSaved = r
                                    android.widget.Toast.makeText(context, "Saved: ${r.path}", android.widget.Toast.LENGTH_LONG).show()
                                }
                                .onFailure { error = it.message ?: "Couldn't save it." }
                            saving = false
                        }
                    },
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("💾 Save to Phone (Downloads)")
                }
            } else {
                // The confirmation banner: the exact path, and Install in one tap.
                Text("✅ Saved to ${s.path}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Button(modifier = Modifier.fillMaxWidth(), onClick = {
                    if (apk.exists()) runCatching { ApkInstaller.install(context, apk) } else gone()
                }) { Text("📲 Install APK") }
            }
            error?.let { Text("⚠️ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    enabled = exists && test?.running != true,
                    onClick = { com.arin.terminal.TestTarget.testInVirtualMaster(context.applicationContext, apk) },
                ) { Text(if (test?.running == true) "Testing…" else "🧪 Test in Virtual Master") }
                TextButton(onClick = { if (apk.exists()) runCatching { ApkInstaller.share(context, apk) } else gone() }) { Text("Share") }
            }
            test?.let { Text(it.text, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
