package com.snowgemm.nexora.ui.components

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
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
import com.snowgemm.nexora.updates.AppUpdate
import com.snowgemm.nexora.updates.UpdateCenter
import com.snowgemm.nexora.updates.UpdateChannel
import com.snowgemm.nexora.updates.UpdatePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun UpdateSettingsCard(
    activityContext: Context,
    showSettingsCard: Boolean = true
) {
    val updater = remember(activityContext) { UpdateCenter(activityContext.applicationContext) }
    var receivesNightly by remember { mutableStateOf(UpdatePreferences.receivesNightly(activityContext)) }
    val channel = if (receivesNightly) UpdateChannel.NIGHTLY else UpdateChannel.STABLE
    var checkRequest by remember { mutableIntStateOf(0) }
    var isChecking by remember { mutableStateOf(false) }
    var isDownloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var update by remember { mutableStateOf<AppUpdate?>(null) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf("Đang kiểm tra kênh cập nhật…") }
    var error by remember { mutableStateOf<String?>(null) }
    var showDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(channel, checkRequest) {
        isChecking = true
        error = null
        try {
            updater.pruneStaleDownloads()
            val found = updater.checkForUpdate(channel)
            update = found
            downloadedApk = null
            if (found != null) {
                message = "Có bản cập nhật · ${found.versionName}"
                showDialog = true
            } else {
                showDialog = false
                message = if (channel == UpdateChannel.STABLE && BuildConfig.FLAVOR == "nightly") {
                    "Bản Stable hiện tại cũ hơn bản đang cài. Đợi bản Stable mới hơn để chuyển kênh."
                } else {
                    "Đã là phiên bản mới nhất trên kênh ${channel.label}."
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
                            "v${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}",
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
                            "Bật để theo dõi Nightly, tắt để theo dõi Stable. Nếu Stable cũ hơn bản đang cài, hãy chờ bản Stable mới hơn.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = receivesNightly,
                        enabled = !isChecking && !isDownloading,
                        onCheckedChange = {
                            receivesNightly = it
                            UpdatePreferences.setReceivesNightly(activityContext, it)
                            downloadedApk = null
                            update = null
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
                    enabled = !isChecking && !isDownloading,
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
            onDismissRequest = { if (!isDownloading) showDialog = false },
            title = { Text("Nexora có bản cập nhật mới") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "${pending.versionName} · build ${pending.versionCode}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "${pending.channel.label} · ${pending.fileName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("Có gì mới", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    MarkdownChangelog(pending.notes.ifBlank { "Chưa có ghi chú phát hành." })
                    AnimatedVisibility(
                        visible = isDownloading,
                        enter = fadeIn() + scaleIn(initialScale = 0.98f),
                        exit = fadeOut()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                            Text(
                                "${(progress * 100).toInt()}% · đang xác minh SHA-256 và chữ ký APK",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (downloadedApk != null) {
                        Text(
                            "Tệp đã xác minh. Android sẽ yêu cầu xác nhận cài đặt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isDownloading,
                    onClick = {
                        val ready = downloadedApk
                        if (ready != null) {
                            runCatching { updater.openInstaller(activityContext, ready) }
                                .onSuccess { opened ->
                                    if (!opened) {
                                        message = "Đã mở cài đặt Android. Cho phép Nexora cài ứng dụng, quay lại và nhấn Cài đặt cập nhật."
                                    }
                                }
                                .onFailure { error = it.message ?: "Không mở được trình cài đặt Android." }
                        } else {
                            scope.launch {
                                isDownloading = true
                                progress = 0f
                                error = null
                                try {
                                    downloadedApk = updater.downloadAndVerify(pending) { done, total ->
                                        progress = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                    }
                                    message = "Đã tải và xác minh. Xác nhận cài đặt trong Android."
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    error = failure.message ?: "Tải cập nhật thất bại."
                                } finally {
                                    isDownloading = false
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        when {
                            downloadedApk != null -> "Cài đặt cập nhật"
                            isDownloading -> "Đang tải…"
                            else -> "Tải cập nhật"
                        }
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { if (!isDownloading) showDialog = false }) { Text("Để sau") }
            }
        )
    }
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
