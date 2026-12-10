package com.snowgemm.nexora.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.snowgemm.nexora.BuildConfig
import com.snowgemm.nexora.packages.ApkInstallPermissionRequiredException
import com.snowgemm.nexora.updates.AppUpdate
import com.snowgemm.nexora.updates.AppUpdateInstaller
import com.snowgemm.nexora.updates.UpdateCenter
import com.snowgemm.nexora.updates.UpdateChannel
import com.snowgemm.nexora.updates.UpdatePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun UpdateSettingsCard(
    activityContext: Context,
    showSettingsCard: Boolean = true
) {
    val updater = remember(activityContext) { UpdateCenter(activityContext.applicationContext) }
    val installer = remember(activityContext) { AppUpdateInstaller(activityContext.applicationContext) }
    val scope = rememberCoroutineScope()
    var receivesNightly by remember { mutableStateOf(UpdatePreferences.receivesNightly(activityContext)) }
    val channel = if (receivesNightly) UpdateChannel.NIGHTLY else UpdateChannel.STABLE
    var checkRequest by remember { mutableIntStateOf(0) }
    var isChecking by remember { mutableStateOf(false) }
    var isDownloading by remember { mutableStateOf(false) }
    var isInstalling by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var downloadedBytes by remember { mutableStateOf(0L) }
    var update by remember { mutableStateOf<AppUpdate?>(null) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf("Đang kiểm tra kênh cập nhật…") }
    var error by remember { mutableStateOf<String?>(null) }
    var showDialog by remember { mutableStateOf(false) }

    LaunchedEffect(channel, checkRequest) {
        isChecking = true
        error = null
        try {
            val found = updater.checkForUpdate(channel)
            update = found
            downloadedApk = found?.let(updater::cachedUpdateFile)
            downloadedBytes = downloadedApk?.length() ?: 0L
            downloadProgress = if (found != null && downloadedApk != null) 1f else 0f
            if (found != null) {
                message = "Có bản cập nhật · \${found.versionName}"
                showDialog = true
            } else {
                downloadedApk = null
                showDialog = false
                message = if (channel == UpdateChannel.STABLE && BuildConfig.FLAVOR == "nightly") {
                    "Bản Stable hiện tại cũ hơn bản đang cài. Đợi bản Stable mới hơn để chuyển kênh."
                } else {
                    "Đã là phiên bản mới nhất trên kênh \${channel.label}."
                }
                if (checkRequest > 0) Toast.makeText(activityContext, message, Toast.LENGTH_SHORT).show()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            message = "Không thể kiểm tra cập nhật."
            error = failure.message ?: "Update check failed."
        } finally {
            isChecking = false
        }
    }

    fun requestInstallPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            activityContext.packageManager.canRequestPackageInstalls()
        ) return true
        return try {
            activityContext.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:\${activityContext.packageName}")
                )
            )
            error = "Cho phép Nexora cài ứng dụng trong Android Settings, sau đó quay lại và nhấn Cài đặt."
            false
        } catch (failure: Exception) {
            error = failure.message ?: "Android không mở được cài đặt quyền cài ứng dụng."
            false
        }
    }

    fun startDownload(pending: AppUpdate) {
        if (isDownloading || isInstalling) return
        scope.launch {
            isDownloading = true
            error = null
            downloadProgress = 0f
            downloadedBytes = 0L
            try {
                val file = updater.downloadUpdate(pending) { copied, total ->
                    downloadedBytes = copied
                    downloadProgress = if (total > 0L) copied.toFloat() / total.toFloat() else 0f
                }
                downloadedApk = file
                message = "Đã tải và xác minh SHA-256. Sẵn sàng cài đặt."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "Không tải được bản cập nhật."
            } finally {
                isDownloading = false
            }
        }
    }

    fun startInstall(pending: AppUpdate) {
        if (isDownloading || isInstalling) return
        val apk = downloadedApk
        if (apk == null || !apk.isFile) {
            startDownload(pending)
            return
        }
        if (!requestInstallPermission()) return
        scope.launch {
            isInstalling = true
            error = null
            try {
                val result = withContext(Dispatchers.IO) {
                    installer.install(pending, apk)
                }
                message = result
                showDialog = false
                apk.delete()
                downloadedApk = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ApkInstallPermissionRequiredException) {
                error = failure.message
            } catch (failure: Exception) {
                error = failure.message ?: "Không thể chuyển bản cập nhật cho Android Installer."
            } finally {
                isInstalling = false
            }
        }
    }

    if (showSettingsCard) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(18.dp).animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Cập nhật ứng dụng", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "v\${BuildConfig.VERSION_NAME} · build \${BuildConfig.VERSION_CODE}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(50)) {
                        Text(
                            channel.label.uppercase(),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("Nhận cập nhật Nightly", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Bật để theo dõi Nightly, tắt để theo dõi Stable. Nexora tự kiểm tra, tải và xác minh APK trước khi chuyển sang Android Installer.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = receivesNightly,
                        enabled = !isChecking && !isDownloading && !isInstalling,
                        onCheckedChange = {
                            receivesNightly = it
                            UpdatePreferences.setReceivesNightly(activityContext, it)
                            update = null
                            downloadedApk = null
                            showDialog = false
                            error = null
                            message = if (it) "Đã chọn kênh Nightly." else "Đã chọn kênh Stable."
                        }
                    )
                }

                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (error != null) Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)

                OutlinedButton(
                    onClick = { checkRequest += 1 },
                    enabled = !isChecking && !isDownloading && !isInstalling,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AnimatedContent(
                        targetState = isChecking,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "update-check"
                    ) { checking ->
                        Text(if (checking) "Đang kiểm tra…" else "Kiểm tra cập nhật")
                    }
                }
            }
        }
    }

    if (showDialog && update != null) {
        val pending = requireNotNull(update)
        AlertDialog(
            onDismissRequest = { if (!isDownloading && !isInstalling) showDialog = false },
            title = { Text("Nexora có bản cập nhật mới") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "\${pending.versionName} · build \${pending.versionCode}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "\${pending.channel.label} · \${pending.fileName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("Có gì mới", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    MarkdownChangelog(pending.notes.ifBlank { "Chưa có ghi chú phát hành." })
                    Text(
                        "Nexora sẽ tải APK vào vùng lưu trữ riêng, kiểm tra SHA-256 và chữ ký ứng dụng, sau đó chuyển cho Android Installer. Android vẫn yêu cầu bạn xác nhận cài đặt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isDownloading || downloadedApk != null) {
                        LinearProgressIndicator(
                            progress = { downloadProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            if (isDownloading) {
                                "Đã tải \${formatUpdateBytes(downloadedBytes)} / \${formatUpdateBytes(pending.sizeBytes)}"
                            } else {
                                "Đã tải xong · \${formatUpdateBytes(pending.sizeBytes)}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        "SHA-256: \${pending.sha256}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (error != null) {
                        Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isDownloading && !isInstalling,
                    onClick = {
                        if (downloadedApk == null) startDownload(pending) else startInstall(pending)
                    }
                ) {
                    Text(
                        when {
                            isDownloading -> "Đang tải…"
                            isInstalling -> "Đang chuẩn bị…"
                            downloadedApk != null -> "Cài đặt bản cập nhật"
                            else -> "Tải bản cập nhật"
                        }
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDownloading && !isInstalling,
                    onClick = { showDialog = false }
                ) { Text("Để sau") }
            }
        )
    }
}

private fun formatUpdateBytes(bytes: Long): String {
    if (bytes < 1024L) return "\${bytes} B"
    val units = listOf("KB", "MB", "GB")
    var value = bytes.toDouble()
    var unit = "B"
    for (candidate in units) {
        value /= 1024.0
        unit = candidate
        if (value < 1024.0 || candidate == "GB") break
    }
    return String.format(java.util.Locale.ROOT, "%.1f %s", value, unit)
}

@Composable
private fun MarkdownChangelog(markdown: String) {
    var inCodeBlock = false
    val codeLines = mutableListOf<String>()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        markdown.lineSequence().take(100).forEach { raw ->
            val line = raw.trimEnd()
            when {
                line.trim().startsWith("```") && !inCodeBlock -> {
                    inCodeBlock = true
                    codeLines.clear()
                }
                line.trim().startsWith("```") && inCodeBlock -> {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                        Text(
                            codeLines.joinToString("\n"),
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    inCodeBlock = false
                }
                inCodeBlock -> codeLines += line
                line.isBlank() -> Unit
                else -> {
                    val item = line.trimStart()
                    val heading = item.startsWith("#")
                    val checked = item.startsWith("- [x] ", ignoreCase = true)
                    val checkbox = checked || item.startsWith("- [ ] ")
                    val bullet = item.startsWith("- ") || item.startsWith("* ") || checkbox
                    val ordered = Regex("^\\d+\\. ").containsMatchIn(item)
                    val body = when {
                        checkbox -> item.drop(6)
                        bullet -> item.drop(2)
                        ordered -> item.replaceFirst(Regex("^\\d+\\. "), "")
                        heading -> item.trimStart('#', ' ')
                        else -> item
                    }
                    val annotated = parseInlineMarkdown(body)
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (bullet || ordered) {
                            Text(if (checkbox) if (checked) "☑" else "☐" else "•", color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            text = annotated,
                            style = if (heading) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
        if (inCodeBlock && codeLines.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                Text(
                    codeLines.joinToString("\n"),
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun parseInlineMarkdown(source: String): AnnotatedString = buildAnnotatedString {
    val pattern = Regex("""(\*\*[^*]+\*\*|\*[^*]+\*|_[^_]+_|`[^`]+`|\[[^\]]+\]\(https://[^)]+\))""")
    var cursor = 0
    pattern.findAll(source).forEach { match ->
        append(source.substring(cursor, match.range.first))
        val token = match.value
        when {
            token.startsWith("**") -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(token.removeSurrounding("**"))
                pop()
            }
            token.startsWith("`") -> {
                pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = MaterialTheme.colorScheme.surfaceVariant))
                append(token.trim('`'))
                pop()
            }
            token.startsWith("[") -> {
                val label = token.substringAfter('[').substringBefore(']')
                val url = token.substringAfter("](").removeSuffix(")")
                val uri = runCatching { java.net.URI(url) }.getOrNull()
                if (uri != null &&
                    uri.scheme.equals("https", ignoreCase = true) &&
                    !uri.host.isNullOrBlank() &&
                    uri.userInfo == null &&
                    uri.port in listOf(-1, 443)
                ) {
                    withLink(
                        LinkAnnotation.Url(
                            url,
                            TextLinkStyles(
                                style = SpanStyle(
                                    color = MaterialTheme.colorScheme.primary,
                                    textDecoration = TextDecoration.Underline
                                )
                            )
                        )
                    ) {
                        append(label)
                    }
                } else {
                    append(label)
                }
            }
            else -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(token.trim('*', '_'))
                pop()
            }
        }
        cursor = match.range.last + 1
    }
    append(source.substring(cursor))
}
