package io.maru.manime.screens

import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.maru.manime.*
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.RegisterTheaterContentEntry
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.nanamiRememberFocus
import io.maru.manime.tv.nanamiVerticalNav
import io.maru.manime.tv.rememberNanamiFocusMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

private enum class SocialFeedScope(val label: String, val isFollowing: Boolean) {
    FOLLOWING("Following", true),
    GLOBAL("Global", false)
}

private enum class SocialActivityTypeFilter(val label: String, val apiValue: String) {
    ALL("All", "ALL"),
    TEXT("Posts", "TEXT"),
    ANIME_LIST("Watch Activity", "ANIME_LIST")
}

private data class MarkdownFormatTool(
    val label: String,
    val prefix: String,
    val suffix: String,
    val placeholder: String
)

private val ANILIST_MARKDOWN_TOOLS = listOf(
    MarkdownFormatTool("Bold", "**", "**", "bold text"),
    MarkdownFormatTool("Italic", "*", "*", "italic text"),
    MarkdownFormatTool("Strike", "~~", "~~", "struck text"),
    MarkdownFormatTool("Spoiler", "~!", "!~", "spoiler text"),
    MarkdownFormatTool("Center", "~~~\n", "\n~~~", "centered text"),
    MarkdownFormatTool("Quote", "> ", "", "quote"),
    MarkdownFormatTool("Heading", "## ", "", "Heading"),
    MarkdownFormatTool("Link", "[", "](https://)", "link label"),
    MarkdownFormatTool("Image", "img220(", ")", "https://"),
    MarkdownFormatTool("YouTube", "youtube(", ")", "video_id_or_url")
)

internal fun applyAniListMarkdownFormat(
    value: TextFieldValue,
    prefix: String,
    suffix: String,
    placeholder: String
): TextFieldValue {
    val text = value.text
    val start = value.selection.min.coerceIn(0, text.length)
    val end = value.selection.max.coerceIn(start, text.length)
    val selected = text.substring(start, end)
    val inner = selected.ifEmpty { placeholder }
    val inserted = prefix + inner + suffix
    val newText = text.substring(0, start) + inserted + text.substring(end)
    val selStart = start + prefix.length
    val selEnd = selStart + inner.length
    return TextFieldValue(
        text = newText,
        selection = TextRange(selStart, selEnd)
    )
}

internal fun formatSocialRelativeTime(unixSeconds: Long): String {
    val diff = (System.currentTimeMillis() / 1000L) - unixSeconds
    return when {
        diff < 60 -> "Just now"
        diff < 3600 -> "${diff / 60}m ago"
        diff < 86400 -> "${diff / 3600}h ago"
        diff < 604800 -> "${diff / 86400}d ago"
        else -> "${diff / 604800}w ago"
    }
}

internal fun composeAniListPostBody(
    text: String,
    uploadedImageUrls: List<String>
): String {
    val cleanText = text.trim()
    val validUrls = uploadedImageUrls.map { it.trim() }.filter { it.startsWith("https://") || it.startsWith("http://") }
    if (validUrls.isEmpty()) return cleanText
    val imgWidth = if (validUrls.size == 1) 420 else 280
    val mediaBlock = validUrls.joinToString("\n") { url -> "img$imgWidth($url)" }
    return if (cleanText.isEmpty()) mediaBlock else "$cleanText\n\n$mediaBlock"
}

private data class PendingPostPhoto(
    val id: String = UUID.randomUUID().toString(),
    val localUri: Uri,
    val isGif: Boolean,
    val uploadedUrl: String? = null,
    val isUploading: Boolean = true,
    val errorMessage: String? = null
)

private object AniListPhotoUploader {
    private const val MAX_BYTES = 25 * 1024 * 1024
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        .build()

    suspend fun uploadToCatbox(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)?.lowercase()?.trim() ?: "image/jpeg"
        val ext = when {
            mime.contains("gif") -> "gif"
            mime.contains("png") -> "png"
            mime.contains("webp") -> "webp"
            else -> "jpg"
        }
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > MAX_BYTES) throw IOException("Photo/GIF is larger than 25 MB.")
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: throw IOException("Could not read selected file.")

        if (bytes.isEmpty()) throw IOException("Selected photo is empty.")

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("reqtype", "fileupload")
            .addFormDataPart(
                "fileToUpload",
                "nanami_${System.currentTimeMillis()}.$ext",
                bytes.toRequestBody(mime.toMediaTypeOrNull())
            )
            .build()

        val request = Request.Builder()
            .url("https://catbox.moe/user/api.php")
            .header("User-Agent", "NanamiAnime/2.1")
            .post(body)
            .build()

        client.newCall(request).execute().use { response ->
            val respText = response.body?.string()?.trim().orEmpty()
            if (!response.isSuccessful || !respText.startsWith("https://")) {
                throw IOException("Upload host rejected file (HTTP ${response.code}).")
            }
            respText
        }
    }
}

data class AniListComposerRequest(
    val title: String,
    val submitLabel: String,
    val placeholder: String,
    val initialText: String,
    val viewerName: String?,
    val viewerAvatar: String?,
    val onDismiss: () -> Unit,
    val onSubmit: suspend (String) -> Unit
)

class AniListComposerHost {
    var activeRequest by mutableStateOf<AniListComposerRequest?>(null)
}

val LocalAniListComposerHost = staticCompositionLocalOf<AniListComposerHost?> { null }

@Composable
fun AniListPostComposerDialog(
    title: String = "Create Post",
    submitLabel: String = "POST",
    placeholder: String = "What's on your mind?",
    initialText: String = "",
    viewerName: String? = null,
    viewerAvatar: String? = null,
    onDismiss: () -> Unit,
    onSubmit: suspend (String) -> Unit
) {
    val host = LocalAniListComposerHost.current
    if (host != null) {
        val latestOnSubmit by rememberUpdatedState(onSubmit)
        val latestOnDismiss by rememberUpdatedState(onDismiss)
        val req = remember(title, submitLabel, placeholder, initialText, viewerName, viewerAvatar) {
            AniListComposerRequest(
                title = title,
                submitLabel = submitLabel,
                placeholder = placeholder,
                initialText = initialText,
                viewerName = viewerName,
                viewerAvatar = viewerAvatar,
                onDismiss = { latestOnDismiss() },
                onSubmit = { body -> latestOnSubmit(body) }
            )
        }
        DisposableEffect(host, req) {
            host.activeRequest = req
            onDispose {
                if (host.activeRequest === req) {
                    host.activeRequest = null
                }
            }
        }
    } else {
        AniListPostComposerOverlay(
            title = title,
            submitLabel = submitLabel,
            placeholder = placeholder,
            initialText = initialText,
            viewerName = viewerName,
            viewerAvatar = viewerAvatar,
            onDismiss = onDismiss,
            onSubmit = onSubmit
        )
    }
}

@Composable
fun AniListPostComposerOverlay(
    title: String = "Create Post",
    submitLabel: String = "POST",
    placeholder: String = "What's on your mind?",
    initialText: String = "",
    viewerName: String? = null,
    viewerAvatar: String? = null,
    onDismiss: () -> Unit,
    onSubmit: suspend (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember(initialText) {
        mutableStateOf(TextFieldValue(initialText, TextRange(initialText.length)))
    }
    var attachments by remember { mutableStateOf<List<PendingPostPhoto>>(emptyList()) }
    var previewMode by remember { mutableStateOf(false) }
    var showFormatBar by remember { mutableStateOf(false) }
    var showYouTubeDialog by remember { mutableStateOf(false) }
    var youtubeInput by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    val editorFocusRequester = remember { FocusRequester() }

    fun startUpload(item: PendingPostPhoto) {
        scope.launch {
            try {
                val url = AniListPhotoUploader.uploadToCatbox(context, item.localUri)
                attachments = attachments.map {
                    if (it.id == item.id) it.copy(uploadedUrl = url, isUploading = false, errorMessage = null)
                    else it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message?.take(60) ?: "Upload failed"
                attachments = attachments.map {
                    if (it.id == item.id) it.copy(
                        isUploading = false,
                        errorMessage = msg
                    ) else it
                }
                Toast.makeText(context, "Image upload failed: $msg", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4)
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val remainingSlots = (4 - attachments.size).coerceAtLeast(0)
        if (remainingSlots == 0) {
            Toast.makeText(context, "You can attach up to 4 photos or GIFs per post.", Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        val toAdd = uris.take(remainingSlots).map { uri ->
            val mime = context.contentResolver.getType(uri)?.lowercase().orEmpty()
            PendingPostPhoto(
                localUri = uri,
                isGif = mime.contains("gif")
            )
        }
        attachments = attachments + toAdd
        toAdd.forEach { startUpload(it) }
    }

    val anyUploading = attachments.any { it.isUploading }
    val uploadedUrls = attachments.mapNotNull { it.uploadedUrl }
    val combinedBody = remember(draft.text, uploadedUrls) {
        composeAniListPostBody(draft.text, uploadedUrls)
    }
    val canSubmit = combinedBody.isNotBlank() && !anyUploading && !isSubmitting

    BackHandler {
        if (!isSubmitting) onDismiss()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
            .pointerInput(Unit) {
                awaitEachGesture {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = CrunchyBgBlack
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Facebook-style Create Post Top Bar (native Activity edge-to-edge status bar inset!)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CrunchySurface)
                        .statusBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(
                            onClick = { if (!isSubmitting) onDismiss() },
                            enabled = !isSubmitting,
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close composer", tint = Color.White)
                        }
                        Text(
                            text = title,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = {
                            if (!canSubmit) return@Button
                            isSubmitting = true
                            scope.launch {
                                try {
                                    onSubmit(combinedBody)
                                    onDismiss()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    Toast.makeText(context, "Couldn't publish right now. Try again.", Toast.LENGTH_SHORT).show()
                                } finally {
                                    isSubmitting = false
                                }
                            }
                        },
                        enabled = canSubmit,
                        modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CrunchyOrange,
                            contentColor = Color.Black,
                            disabledContainerColor = CrunchyCardBg,
                            disabledContentColor = MaruTextMuted
                        ),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                color = Color.Black,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(15.dp)
                            )
                        } else {
                            Text(
                                text = if (anyUploading) "UPLOADING…" else submitLabel,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }

                HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

                // Author Identity Header (Avatar + Name + Public pill + Preview switch)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (!viewerAvatar.isNullOrBlank()) {
                            CrossfadeImage(
                                model = viewerAvatar,
                                contentDescription = viewerName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .border(BorderStroke(1.5.dp, CrunchyOrange), CircleShape)
                            )
                        } else {
                            Surface(shape = CircleShape, color = CrunchyCardBg, modifier = Modifier.size(44.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Person, contentDescription = null, tint = MaruTextMuted, modifier = Modifier.size(22.dp))
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = viewerName?.ifBlank { "AniList Member" } ?: "AniList Member",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = CrunchyCardBg,
                                border = BorderStroke(1.dp, CrunchyBorder)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Public,
                                        contentDescription = null,
                                        tint = CrunchyTeal,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = if (submitLabel.equals("REPLY", ignoreCase = true)) "Reply · AniList" else "Public · AniList",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaruTextMuted
                                    )
                                }
                            }
                        }
                    }

                    Surface(
                        onClick = { previewMode = !previewMode },
                        shape = RoundedCornerShape(18.dp),
                        color = if (previewMode) CrunchyTeal.copy(alpha = 0.22f) else CrunchyCardBg,
                        border = BorderStroke(1.dp, if (previewMode) CrunchyTeal else CrunchyBorder),
                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = if (previewMode) Icons.Default.Edit else Icons.Default.Visibility,
                                contentDescription = null,
                                tint = if (previewMode) CrunchyTeal else Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (previewMode) "Edit" else "Preview",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (previewMode) CrunchyTeal else Color.White
                            )
                        }
                    }
                }

                // Open Scrollable Canvas (Borderless Facebook-style text + live photo/GIF grid OR rendered Preview)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (!previewMode) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = if (attachments.isEmpty()) 160.dp else 96.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    runCatching { editorFocusRequester.requestFocus() }
                                }
                        ) {
                            if (draft.text.isEmpty()) {
                                Text(
                                    text = if (!viewerName.isNullOrBlank() && placeholder == "What's on your mind?") {
                                        "What are you watching, $viewerName?"
                                    } else {
                                        placeholder
                                    },
                                    fontSize = 17.sp,
                                    color = MaruTextMuted,
                                    lineHeight = 24.sp
                                )
                            }
                            BasicTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                textStyle = TextStyle(
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    lineHeight = 24.sp
                                ),
                                cursorBrush = SolidColor(CrunchyOrange),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(editorFocusRequester)
                            )
                        }

                        // Attached Photos / GIFs Live Preview Grid (Facebook-style!)
                        if (attachments.isNotEmpty()) {
                            if (attachments.size == 1) {
                                ComposerPhotoTile(
                                    photo = attachments.first(),
                                    onRemove = { id -> attachments = attachments.filterNot { it.id == id } },
                                    onRetry = { photo ->
                                        attachments = attachments.map {
                                            if (it.id == photo.id) it.copy(isUploading = true, errorMessage = null) else it
                                        }
                                        startUpload(photo)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 160.dp, max = 300.dp)
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    attachments.chunked(2).forEach { rowItems ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            rowItems.forEach { photo ->
                                                ComposerPhotoTile(
                                                    photo = photo,
                                                    onRemove = { id -> attachments = attachments.filterNot { it.id == id } },
                                                    onRetry = { p ->
                                                        attachments = attachments.map {
                                                            if (it.id == p.id) it.copy(isUploading = true, errorMessage = null) else it
                                                        }
                                                        startUpload(p)
                                                    },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(164.dp)
                                                )
                                            }
                                            if (rowItems.size == 1) {
                                                Spacer(modifier = Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "LIVE ANILIST PREVIEW",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = CrunchyTeal
                                )
                                if (combinedBody.isBlank()) {
                                    Text(
                                        text = "Write something or attach a photo/GIF to preview your post.",
                                        fontSize = 13.sp,
                                        color = MaruTextMuted
                                    )
                                } else {
                                    AniListMarkdownText(markdown = combinedBody)
                                }
                            }
                        }
                    }
                }

                // Collapsible AniList Markdown Formatting Strip
                AnimatedVisibility(visible = showFormatBar && !previewMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CrunchySurface)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ANILIST_MARKDOWN_TOOLS.forEach { tool ->
                            Surface(
                                onClick = {
                                    draft = applyAniListMarkdownFormat(
                                        value = draft,
                                        prefix = tool.prefix,
                                        suffix = tool.suffix,
                                        placeholder = tool.placeholder
                                    )
                                },
                                shape = RoundedCornerShape(6.dp),
                                color = CrunchyCardBg,
                                border = BorderStroke(1.dp, CrunchyBorder),
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                            ) {
                                Text(
                                    text = tool.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CrunchyTeal,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                // Classic Facebook-Style Bottom "Add to your post" Action Dock
                // Native Activity WindowInsets: sits cleanly above gesture/3-button nav bar and lifts with keyboard!
                Surface(
                    color = CrunchySurface,
                    border = BorderStroke(1.dp, CrunchyBorder),
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Add to your post",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    mediaPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PhotoLibrary,
                                    contentDescription = "Attach photo or GIF",
                                    tint = Color(0xFF45BD62),
                                    modifier = Modifier.size(23.dp)
                                )
                            }

                            IconButton(
                                onClick = {
                                    previewMode = false
                                    draft = applyAniListMarkdownFormat(draft, "~!", "!~", "spoiler")
                                },
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VisibilityOff,
                                    contentDescription = "Insert spoiler",
                                    tint = CrunchyOrange,
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            IconButton(
                                onClick = {
                                    youtubeInput = ""
                                    showYouTubeDialog = true
                                },
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SmartDisplay,
                                    contentDescription = "Embed YouTube video",
                                    tint = Color(0xFFF3425F),
                                    modifier = Modifier.size(23.dp)
                                )
                            }

                            IconButton(
                                onClick = {
                                    previewMode = false
                                    showFormatBar = !showFormatBar
                                },
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.TextFields,
                                    contentDescription = "Toggle AniList Markdown toolbar",
                                    tint = if (showFormatBar) CrunchyTeal else MaruTextMuted,
                                    modifier = Modifier.size(23.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showYouTubeDialog) {
        AlertDialog(
            onDismissRequest = { showYouTubeDialog = false },
            containerColor = CrunchySurface,
            title = {
                Text("Embed YouTube Video", color = Color.White, fontWeight = FontWeight.Bold)
            },
            text = {
                OutlinedTextField(
                    value = youtubeInput,
                    onValueChange = { youtubeInput = it },
                    placeholder = { Text("Paste YouTube URL or video ID", fontSize = 12.5.sp, color = MaruTextMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CrunchyOrange,
                        unfocusedBorderColor = CrunchyBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val vid = extractYouTubeVideoId(youtubeInput)
                        if (vid != null) {
                            val tag = "youtube($vid)"
                            val updated = if (draft.text.isBlank()) tag else "${draft.text.trimEnd()}\n$tag"
                            draft = TextFieldValue(updated, TextRange(updated.length))
                            showYouTubeDialog = false
                        } else {
                            Toast.makeText(context, "Paste a valid YouTube link or ID.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                ) {
                    Text("Embed", color = CrunchyOrange, fontWeight = FontWeight.ExtraBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showYouTubeDialog = false },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                ) {
                    Text("Cancel", color = Color.White)
                }
            }
        )
    }
}

@Composable
private fun ComposerPhotoTile(
    photo: PendingPostPhoto,
    onRemove: (String) -> Unit,
    onRetry: (PendingPostPhoto) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(CrunchyCardBg)
            .border(BorderStroke(1.dp, CrunchyBorder), RoundedCornerShape(10.dp))
    ) {
        CrossfadeImage(
            model = photo.localUri,
            contentDescription = "Attached photo",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        if (photo.isGif) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color(0xCC0B0C0F),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            ) {
                Text(
                    text = "GIF",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = CrunchyTeal,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        if (photo.isUploading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x88000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CircularProgressIndicator(
                        color = CrunchyOrange,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(26.dp)
                    )
                    Text(
                        text = "Uploading…",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        } else if (photo.errorMessage != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xAA1A0B0B))
                    .clickable { onRetry(photo) },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(8.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Retry upload", tint = CrunchyOrange, modifier = Modifier.size(22.dp))
                    Text(
                        text = "Upload failed · Tap to retry",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF8A80)
                    )
                }
            }
        }

        IconButton(
            onClick = { onRemove(photo.id) },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(28.dp)
                .nanamiFocusHighlight(MaruDanger, cornerRadius = 14.dp)
                .background(Color(0xCC0B0C0F), CircleShape)
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Remove photo",
                tint = Color.White,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
fun AniListActivityCard(
    act: AniListActivity,
    anilistToken: String,
    viewerUsername: String,
    knownDubIds: Set<Int>,
    isLiked: Boolean,
    likeCount: Int,
    isLikePending: Boolean,
    isRepliesOpen: Boolean,
    isLoadingReplies: Boolean,
    repliesLoadFailed: Boolean,
    replies: List<ActivityReply>,
    replyDraft: String,
    isSendingReply: Boolean,
    onToggleLike: () -> Unit,
    onToggleReplies: () -> Unit,
    onRetryReplies: () -> Unit,
    onReplyDraftChange: (String) -> Unit,
    onSendReply: (String) -> Unit,
    onOpenRichReply: () -> Unit,
    onDeleteOwnPost: (() -> Unit)? = null,
    onAnimeClick: (AnimeMedia) -> Unit,
    onUserClick: (String) -> Unit,
    topUpEscape: (() -> Boolean)? = null,
    topFocusModifier: Modifier = Modifier,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val replyLikeState = remember(act.id) { mutableStateMapOf<Int, Pair<Boolean, Int>>() }
    val pendingReplyLikes = remember(act.id) { mutableStateMapOf<Int, Boolean>() }
    val isOwnTextPost = act.type == "TEXT" &&
        viewerUsername.isNotBlank() &&
        act.userName.equals(viewerUsername, ignoreCase = true) &&
        onDeleteOwnPost != null
    val topUpMod = if (topUpEscape != null) Modifier.nanamiVerticalNav(onUp = topUpEscape) else Modifier

    GlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .then(topFocusModifier)
                        .then(topUpMod)
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                        .clickable { onUserClick(act.userName) }
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (act.userAvatar != null) {
                        CrossfadeImage(
                            model = act.userAvatar,
                            contentDescription = act.userName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .border(BorderStroke(1.dp, CrunchyOrange), CircleShape)
                        )
                    } else {
                        Surface(
                            shape = CircleShape,
                            color = CrunchyCardBg,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Person, contentDescription = null, tint = MaruTextMuted)
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = act.userName,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        if (act.type == "ANIME_LIST" && act.status != null) {
                            val prog = act.progress?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                            val statusStr = if (prog != null) "${act.status} $prog" else act.status
                            Text(
                                text = statusStr.replaceFirstChar { it.uppercase() },
                                fontSize = 11.5.sp,
                                color = CrunchyOrange
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (act.createdAt > 0L) {
                        Text(
                            text = formatSocialRelativeTime(act.createdAt),
                            fontSize = 11.sp,
                            color = MaruTextMuted
                        )
                    }
                    if (isOwnTextPost) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .then(topUpMod)
                                .nanamiFocusHighlight(MaruDanger, cornerRadius = 14.dp)
                                .clickable { onDeleteOwnPost?.invoke() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "Delete post",
                                tint = MaruTextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            if (!act.text.isNullOrBlank()) {
                AniListMarkdownText(
                    markdown = act.text,
                    fontSize = 13.5.sp,
                    lineHeight = 19.5.sp,
                    color = Color.White,
                    onUserClick = onUserClick
                )
            }

            if (act.mediaTitle != null) {
                val rawMedia = act.rawMedia
                val mediaIsDub = rawMedia != null && (rawMedia.hasEnglishDub || rawMedia.mediaId in knownDubIds)
                Surface(
                    onClick = { rawMedia?.let(onAnimeClick) },
                    enabled = rawMedia != null,
                    shape = RoundedCornerShape(4.dp),
                    color = CrunchySurface,
                    border = BorderStroke(1.dp, CrunchyBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (act.mediaCover != null) {
                            CrossfadeImage(
                                model = act.mediaCover,
                                contentDescription = act.mediaTitle,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .width(42.dp)
                                    .height(60.dp)
                                    .clip(RoundedCornerShape(3.dp))
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = act.mediaTitle,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            if (rawMedia != null) {
                                Text(
                                    text = if (mediaIsDub) "Dub | Sub • Tap to Watch" else "Subtitled • Tap to Watch",
                                    fontSize = 11.sp,
                                    color = if (mediaIsDub) CrunchyTeal else MaruTextMuted
                                )
                            }
                        }
                        if (rawMedia != null) {
                            Icon(Icons.Default.PlayCircleOutline, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                        .clickable(enabled = !isLikePending && anilistToken.isNotBlank()) { onToggleLike() }
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = if (isLiked) "Remove like" else "Like",
                        tint = if (isLiked) CrunchyOrange else MaruTextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "$likeCount",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isLiked) CrunchyOrange else MaruTextMuted
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .nanamiFocusHighlight(CrunchyTeal, cornerRadius = 6.dp)
                        .clickable { onToggleReplies() }
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ChatBubbleOutline,
                        contentDescription = if (isRepliesOpen) "Hide replies" else "Show replies",
                        tint = if (isRepliesOpen) CrunchyTeal else MaruTextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    val replyTotal = replies.size.takeIf { it > act.replyCount } ?: act.replyCount
                    Text(
                        text = "$replyTotal Replies",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isRepliesOpen) CrunchyTeal else MaruTextMuted
                    )
                }
            }

            AnimatedVisibility(
                visible = isRepliesOpen,
                enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CrunchySurface, RoundedCornerShape(6.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isLoadingReplies && replies.isEmpty()) {
                        Text("Loading replies…", fontSize = 11.5.sp, color = MaruTextMuted)
                    } else if (replies.isEmpty() && !repliesLoadFailed) {
                        Text("No replies yet.", fontSize = 11.5.sp, color = MaruTextMuted)
                    } else {
                        replies.forEach { rep ->
                            val repLike = replyLikeState[rep.id] ?: Pair(rep.isLiked, rep.likeCount)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                if (rep.userAvatar != null) {
                                    CrossfadeImage(
                                        model = rep.userAvatar,
                                        contentDescription = rep.userName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .focusProperties { canFocus = false }
                                            .clickable { onUserClick(rep.userName) }
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = rep.userName,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = CrunchyOrange,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                                .clickable { onUserClick(rep.userName) }
                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (rep.createdAt > 0L) {
                                                Text(
                                                    text = formatSocialRelativeTime(rep.createdAt),
                                                    fontSize = 10.5.sp,
                                                    color = MaruTextMuted
                                                )
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                                    .clickable(
                                                        enabled = anilistToken.isNotBlank() && pendingReplyLikes[rep.id] != true
                                                    ) {
                                                        val prev = repLike
                                                        val nextLiked = !prev.first
                                                        val nextCount = (prev.second + if (nextLiked) 1 else -1).coerceAtLeast(0)
                                                        pendingReplyLikes[rep.id] = true
                                                        replyLikeState[rep.id] = Pair(nextLiked, nextCount)
                                                        scope.launch {
                                                            try {
                                                                val res = withContext(Dispatchers.IO) {
                                                                    AniListClient.toggleActivityReplyLike(rep.id, anilistToken)
                                                                }
                                                                replyLikeState[rep.id] = res
                                                            } catch (e: CancellationException) {
                                                                throw e
                                                            } catch (_: Exception) {
                                                                replyLikeState[rep.id] = prev
                                                                Toast.makeText(context, "Couldn't update reply like.", Toast.LENGTH_SHORT).show()
                                                            } finally {
                                                                pendingReplyLikes.remove(rep.id)
                                                            }
                                                        }
                                                    }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Icon(
                                                    imageVector = if (repLike.first) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                                    contentDescription = "Like reply",
                                                    tint = if (repLike.first) CrunchyOrange else MaruTextMuted,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                if (repLike.second > 0) {
                                                    Text(
                                                        text = "${repLike.second}",
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = if (repLike.first) CrunchyOrange else MaruTextMuted
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    AniListMarkdownText(
                                        markdown = rep.text,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp,
                                        color = Color.White,
                                        onUserClick = onUserClick
                                    )
                                }
                            }
                        }
                    }
                    if (repliesLoadFailed) {
                        Text(
                            text = describeAniListFailure(null, "Couldn't load replies."),
                            color = MaruTextMuted,
                            fontSize = 12.sp
                        )
                        TextButton(
                            onClick = onRetryReplies,
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                        ) {
                            Text("Try again", color = CrunchyOrange)
                        }
                    }

                    if (anilistToken.isNotBlank()) {
                        val replyFocusManager = LocalFocusManager.current
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = replyDraft,
                                onValueChange = onReplyDraftChange,
                                placeholder = { Text("Write a reply…", fontSize = 11.5.sp, color = MaruTextMuted) },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, matchDescendants = true)
                                    .onPreviewKeyEvent { keyEvent ->
                                        if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when (keyEvent.key) {
                                            Key.DirectionDown -> {
                                                replyFocusManager.moveFocus(FocusDirection.Down)
                                                true
                                            }
                                            Key.DirectionUp -> {
                                                replyFocusManager.moveFocus(FocusDirection.Up)
                                                true
                                            }
                                            else -> false
                                        }
                                    },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = CrunchyOrange,
                                    unfocusedBorderColor = CrunchyBorder,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White
                                )
                            )
                            IconButton(
                                onClick = onOpenRichReply,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .nanamiFocusHighlight(CrunchyTeal, cornerRadius = 6.dp)
                                    .background(CrunchyCardBg)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.EditNote,
                                    contentDescription = "Open full reply composer",
                                    tint = CrunchyTeal,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Button(
                                onClick = {
                                    val trimmed = replyDraft.trim()
                                    if (trimmed.isNotEmpty() && !isSendingReply) onSendReply(trimmed)
                                },
                                enabled = replyDraft.isNotBlank() && !isSendingReply,
                                modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send reply", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AniListSocialScreen(
    user: AniListUser?,
    anilistToken: String,
    hideNsfwContent: Boolean = true,
    isTabMode: Boolean = false,
    onLoginClick: (() -> Unit)? = null,
    onBack: () -> Unit,
    onAnimeClick: (AnimeMedia) -> Unit,
    onUserClick: (String) -> Unit,
    onActivityPosted: (AniListActivity) -> Unit = {},
    onActivityDeleted: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val knownDubIds by KnownDubRegistry.dubbedIds.collectAsState()

    var selectedScope by rememberSaveable(anilistToken.isNotBlank()) {
        mutableStateOf(if (anilistToken.isNotBlank()) SocialFeedScope.FOLLOWING else SocialFeedScope.GLOBAL)
    }
    var selectedType by rememberSaveable { mutableStateOf(SocialActivityTypeFilter.ALL) }
    var page by remember { mutableIntStateOf(1) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var feed by remember { mutableStateOf<List<AniListActivity>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var loadMoreJob by remember { mutableStateOf<Job?>(null) }
    var hasMore by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<Throwable?>(null) }

    var showPostComposer by remember { mutableStateOf(false) }
    var richReplyTarget by remember { mutableStateOf<AniListActivity?>(null) }
    var deletePostCandidate by remember { mutableStateOf<AniListActivity?>(null) }

    val likedStateMap = remember { mutableStateMapOf<Int, Pair<Boolean, Int>>() }
    val pendingLikes = remember { mutableStateMapOf<Int, Boolean>() }
    var expandedReplyActivityId by remember { mutableStateOf<Int?>(null) }
    val repliesByActivity = remember { mutableStateMapOf<Int, List<ActivityReply>>() }
    val draftsByActivity = remember { mutableStateMapOf<Int, String>() }
    val pendingReplies = remember { mutableStateMapOf<Int, Boolean>() }
    var isLoadingReplies by remember { mutableStateOf(false) }
    var repliesLoadFailed by remember { mutableStateOf(false) }
    var replyReload by remember { mutableIntStateOf(0) }

    androidx.activity.compose.BackHandler(enabled = !isTabMode) { onBack() }

    LaunchedEffect(selectedScope, selectedType, anilistToken, reloadNonce) {
        loadMoreJob?.cancel()
        loadMoreJob = null
        isLoadingMore = false
        isLoading = true
        loadFailed = false
        loadError = null
        page = 1
        try {
            val fresh = withContext(Dispatchers.IO) {
                AniListClient.getActivities(
                    page = 1,
                    perPage = 25,
                    isFollowing = selectedScope.isFollowing,
                    token = anilistToken.ifBlank { null },
                    typeFilter = selectedType.apiValue
                )
            }
            feed = fresh.distinctBy(AniListActivity::id)
            hasMore = fresh.size >= 15
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadFailed = true
            loadError = e
        } finally {
            isLoading = false
        }
    }

    LaunchedEffect(expandedReplyActivityId, replyReload) {
        val targetId = expandedReplyActivityId ?: return@LaunchedEffect
        isLoadingReplies = true
        repliesLoadFailed = false
        try {
            repliesByActivity[targetId] = withContext(Dispatchers.IO) {
                AniListClient.getActivityReplies(targetId, anilistToken.ifBlank { null })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            repliesLoadFailed = true
        } finally {
            isLoadingReplies = false
        }
    }

    val visibleFeed = remember(feed, hideNsfwContent) {
        if (!hideNsfwContent) feed
        else feed.filter { it.type == "TEXT" || it.rawMedia?.isVisibleWithNsfwHidden == true }
    }

    val socialListState = rememberLazyListState()
    val socialFilterScroll = rememberScrollState()
    val topBarActiveRequester = LocalTheaterTopBarActiveRequester.current
    val headerMemory = rememberNanamiFocusMemory(isTabMode)
    val filterMemory = rememberNanamiFocusMemory()
    val feedMemory = rememberNanamiFocusMemory(selectedScope, selectedType)

    fun jumpToTopBar(): Boolean =
        topBarActiveRequester?.let { runCatching { it.requestFocus(); true }.getOrDefault(false) } == true

    fun jumpToHeader(): Boolean {
        if (headerMemory.requestLast()) return true
        for (k in listOf("profile", "post", "signin", "refresh", "back")) {
            if (headerMemory.requestKey(k)) return true
        }
        return false
    }

    fun jumpToFilters(): Boolean {
        if (filterMemory.requestLast()) return true
        if (filterMemory.requestKey("scope_${selectedScope.name}")) return true
        if (filterMemory.requestKey("scope_${SocialFeedScope.FOLLOWING.name}")) return true
        return filterMemory.requestKey("scope_${SocialFeedScope.GLOBAL.name}")
    }

    fun jumpToFeed(): Boolean {
        if (feedMemory.requestLast()) return true
        if (anilistToken.isNotBlank() && feedMemory.requestKey("composer")) return true
        if (loadFailed && visibleFeed.isEmpty() && feedMemory.requestKey("retry")) return true
        val firstAct = visibleFeed.firstOrNull() ?: return false
        return feedMemory.requestKey("act_${firstAct.id}")
    }

    RegisterTheaterContentEntry {
        jumpToHeader() || jumpToFilters() || jumpToFeed()
    }

    val headerNav = Modifier.nanamiVerticalNav(
        onUp = { jumpToTopBar() },
        onDown = { jumpToFilters() || jumpToFeed() }
    )
    val filterNav = Modifier.nanamiVerticalNav(
        onUp = { jumpToHeader() || jumpToTopBar() },
        onDown = { jumpToFeed() }
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
            .then(if (isTabMode) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxSize()
        ) {
        // Top Header (compact action strip in tab mode; full header with back button when pushed)
        if (!isTabMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CrunchySurface)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .nanamiRememberFocus("back", headerMemory)
                            .then(headerNav)
                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Column {
                        Text(
                            text = "AniList Social",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                        Text(
                            text = if (selectedScope == SocialFeedScope.FOLLOWING) "Friends & following feed" else "Global AniList feed",
                            fontSize = 11.sp,
                            color = MaruTextMuted
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = { reloadNonce++ },
                        enabled = !isLoading,
                        modifier = Modifier
                            .nanamiRememberFocus("refresh", headerMemory)
                            .then(headerNav)
                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh social feed", tint = Color.White)
                    }
                    if (anilistToken.isNotBlank()) {
                        Button(
                            onClick = { showPostComposer = true },
                            modifier = Modifier
                                .nanamiRememberFocus("post", headerMemory)
                                .then(headerNav)
                                .nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("POST", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                        }
                    }
                }
            }

            HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (selectedScope == SocialFeedScope.FOLLOWING) "Friends & following feed" else "Global AniList feed",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaruTextMuted
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = { reloadNonce++ },
                        enabled = !isLoading,
                        modifier = Modifier
                            .size(36.dp)
                            .nanamiRememberFocus("refresh", headerMemory)
                            .then(headerNav)
                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Refresh social feed",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (user != null) {
                        OutlinedButton(
                            onClick = { onUserClick(user.name) },
                            border = BorderStroke(1.dp, CrunchyBorder),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp),
                            modifier = Modifier
                                .height(34.dp)
                                .nanamiRememberFocus("profile", headerMemory)
                                .then(headerNav)
                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                        ) {
                            Icon(Icons.Default.People, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("PROFILE", color = CrunchyOrange, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                        }
                    }
                    if (anilistToken.isNotBlank()) {
                        Button(
                            onClick = { showPostComposer = true },
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .height(34.dp)
                                .nanamiRememberFocus("post", headerMemory)
                                .then(headerNav)
                                .nanamiFocusHighlight(Color.White, cornerRadius = 6.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("POST", fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                        }
                    } else if (onLoginClick != null) {
                        OutlinedButton(
                            onClick = onLoginClick,
                            border = BorderStroke(1.dp, CrunchyOrange),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .height(34.dp)
                                .nanamiRememberFocus("signin", headerMemory)
                                .then(headerNav)
                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                        ) {
                            Text("Sign In", color = CrunchyOrange, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }

        // Scope & Type Filters
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .nanamiDragScroll(socialFilterScroll, Orientation.Horizontal)
                .horizontalScroll(socialFilterScroll)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SocialFeedScope.entries.forEach { scopeOpt ->
                val active = selectedScope == scopeOpt
                Surface(
                    onClick = { selectedScope = scopeOpt },
                    shape = RoundedCornerShape(18.dp),
                    color = if (active) CrunchyOrange else CrunchyCardBg,
                    border = BorderStroke(1.dp, if (active) CrunchyOrange else CrunchyBorder),
                    modifier = Modifier
                        .nanamiRememberFocus("scope_${scopeOpt.name}", filterMemory)
                        .then(filterNav)
                        .nanamiFocusHighlight(if (active) Color.White else CrunchyOrange, cornerRadius = 18.dp)
                ) {
                    Text(
                        text = scopeOpt.label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (active) Color.Black else Color.White,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(18.dp)
                    .background(CrunchyBorder)
            )

            SocialActivityTypeFilter.entries.forEach { typeOpt ->
                val active = selectedType == typeOpt
                Surface(
                    onClick = { selectedType = typeOpt },
                    shape = RoundedCornerShape(18.dp),
                    color = if (active) CrunchyTeal.copy(alpha = 0.22f) else CrunchySurface,
                    border = BorderStroke(1.dp, if (active) CrunchyTeal else CrunchyBorder),
                    modifier = Modifier
                        .nanamiRememberFocus("type_${typeOpt.name}", filterMemory)
                        .then(filterNav)
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                ) {
                    Text(
                        text = typeOpt.label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (active) CrunchyTeal else MaruTextMuted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        if (isLoading && visibleFeed.isNotEmpty()) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = CrunchyOrange,
                trackColor = Color.Transparent
            )
        }

        val miniBottom = LocalNanamiMiniplayerBottomPadding.current
        LazyColumn(
            state = socialListState,
            modifier = Modifier
                .fillMaxSize()
                .nanamiDragScroll(socialListState, Orientation.Vertical),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp + miniBottom),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Dedicated Composer Prompt Card
            if (anilistToken.isNotBlank()) {
                item(key = "social_composer_card") {
                    Surface(
                        onClick = { showPostComposer = true },
                        shape = RoundedCornerShape(8.dp),
                        color = CrunchySurface,
                        border = BorderStroke(1.dp, CrunchyBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .nanamiRememberFocus("composer", feedMemory)
                            .nanamiVerticalNav(onUp = { jumpToFilters() || jumpToHeader() })
                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (user?.avatarUrl != null) {
                                CrossfadeImage(
                                    model = user.avatarUrl,
                                    contentDescription = user.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .border(BorderStroke(1.dp, CrunchyOrange), CircleShape)
                                )
                            } else {
                                Surface(shape = CircleShape, color = CrunchyCardBg, modifier = Modifier.size(34.dp)) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Edit, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(17.dp))
                                    }
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Write a status post…",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Supports spoilers, images, centered blocks & live preview",
                                    fontSize = 11.sp,
                                    color = MaruTextMuted
                                )
                            }
                            Icon(Icons.Default.AddCircleOutline, contentDescription = "Compose post", tint = CrunchyOrange, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }

            if (isLoading && visibleFeed.isEmpty()) {
                item(key = "social_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = CrunchyOrange)
                    }
                }
            } else if (loadFailed && visibleFeed.isEmpty()) {
                item(key = "social_error") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = describeAniListFailure(loadError, "Couldn't load AniList Social right now."),
                            color = MaruTextMuted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 520.dp)
                        )
                        Button(
                            onClick = { reloadNonce++ },
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                            modifier = Modifier
                                .nanamiRememberFocus("retry", feedMemory)
                                .then(
                                    if (anilistToken.isBlank()) Modifier.nanamiVerticalNav(onUp = { jumpToFilters() || jumpToHeader() })
                                    else Modifier
                                )
                                .nanamiFocusHighlight(Color.White, cornerRadius = 20.dp)
                        ) {
                            Text("Try Again", fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            } else if (visibleFeed.isEmpty()) {
                item(key = "social_empty") {
                    Text(
                        text = if (selectedScope == SocialFeedScope.FOLLOWING) {
                            "No recent activity from people you follow. Try switching to Global!"
                        } else {
                            "No activity matched this filter."
                        },
                        color = MaruTextMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                }
            }

            itemsIndexed(visibleFeed, key = { _, it -> "social_act_${it.id}" }) { idx, act ->
                val likeInfo = likedStateMap[act.id] ?: Pair(act.isLiked, act.likeCount)
                val isRepliesOpen = expandedReplyActivityId == act.id
                val loadedReplies = repliesByActivity[act.id].orEmpty()
                val replyDraft = draftsByActivity[act.id].orEmpty()
                val isSendingReply = pendingReplies[act.id] == true

                AniListActivityCard(
                    act = act,
                    anilistToken = anilistToken,
                    viewerUsername = user?.name.orEmpty(),
                    knownDubIds = knownDubIds,
                    isLiked = likeInfo.first,
                    likeCount = likeInfo.second,
                    isLikePending = pendingLikes[act.id] == true,
                    isRepliesOpen = isRepliesOpen,
                    isLoadingReplies = isLoadingReplies,
                    repliesLoadFailed = repliesLoadFailed,
                    replies = loadedReplies,
                    replyDraft = replyDraft,
                    isSendingReply = isSendingReply,
                    onToggleLike = {
                        if (pendingLikes[act.id] == true) return@AniListActivityCard
                        val nextLiked = !likeInfo.first
                        val nextCount = (likeInfo.second + if (nextLiked) 1 else -1).coerceAtLeast(0)
                        pendingLikes[act.id] = true
                        likedStateMap[act.id] = Pair(nextLiked, nextCount)
                        scope.launch {
                            try {
                                val res = withContext(Dispatchers.IO) {
                                    AniListClient.toggleActivityLike(act.id, anilistToken)
                                }
                                likedStateMap[act.id] = res
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                likedStateMap[act.id] = likeInfo
                                Toast.makeText(context, "Couldn't update the like.", Toast.LENGTH_SHORT).show()
                            } finally {
                                pendingLikes.remove(act.id)
                            }
                        }
                    },
                    onToggleReplies = {
                        expandedReplyActivityId = if (isRepliesOpen) null else act.id
                    },
                    onRetryReplies = { replyReload++ },
                    onReplyDraftChange = { draftsByActivity[act.id] = it },
                    onSendReply = { text ->
                        if (pendingReplies[act.id] == true) return@AniListActivityCard
                        pendingReplies[act.id] = true
                        scope.launch {
                            try {
                                val created = withContext(Dispatchers.IO) {
                                    AniListClient.postActivityReply(act.id, text, anilistToken)
                                }
                                val existing = repliesByActivity[act.id].orEmpty()
                                repliesByActivity[act.id] = (existing + created).distinctBy { it.id }
                                draftsByActivity.remove(act.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                Toast.makeText(context, "Couldn't send reply.", Toast.LENGTH_SHORT).show()
                            } finally {
                                pendingReplies.remove(act.id)
                            }
                        }
                    },
                    onOpenRichReply = { richReplyTarget = act },
                    onDeleteOwnPost = { deletePostCandidate = act },
                    onAnimeClick = onAnimeClick,
                    onUserClick = onUserClick,
                    topUpEscape = if (idx == 0 && anilistToken.isBlank()) ({ jumpToFilters() || jumpToHeader() }) else null,
                    topFocusModifier = Modifier.nanamiRememberFocus("act_${act.id}", feedMemory)
                )
            }

            if (hasMore && visibleFeed.isNotEmpty()) {
                item(key = "social_load_more") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (isLoadingMore || isLoading) return@OutlinedButton
                                isLoadingMore = true
                                val nextPage = page + 1
                                val reqScope = selectedScope
                                val reqType = selectedType
                                loadMoreJob?.cancel()
                                loadMoreJob = scope.launch {
                                    try {
                                        val more = withContext(Dispatchers.IO) {
                                            AniListClient.getActivities(
                                                page = nextPage,
                                                perPage = 25,
                                                isFollowing = reqScope.isFollowing,
                                                token = anilistToken.ifBlank { null },
                                                typeFilter = reqType.apiValue
                                            )
                                        }
                                        if (reqScope != selectedScope || reqType != selectedType) return@launch
                                        if (more.isEmpty()) {
                                            hasMore = false
                                        } else {
                                            page = nextPage
                                            feed = (feed + more).distinctBy(AniListActivity::id)
                                            hasMore = more.size >= 15
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        Toast.makeText(context, "Couldn't load more posts.", Toast.LENGTH_SHORT).show()
                                    } finally {
                                        isLoadingMore = false
                                    }
                                }
                            },
                            enabled = !isLoadingMore,
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp),
                            border = BorderStroke(1.dp, CrunchyBorder),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            if (isLoadingMore) {
                                CircularProgressIndicator(color = CrunchyOrange, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            } else {
                                Text("Load More", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
        }
    }

    if (showPostComposer) {
        AniListPostComposerDialog(
            title = "New AniList Post",
            submitLabel = "POST",
            viewerName = user?.name,
            viewerAvatar = user?.avatarUrl,
            onDismiss = { showPostComposer = false },
            onSubmit = { text ->
                val posted = withContext(Dispatchers.IO) {
                    AniListClient.postTextActivity(text, anilistToken)
                }
                feed = listOf(posted) + feed.filterNot { it.id == posted.id }
                onActivityPosted(posted)
            }
        )
    }

    richReplyTarget?.let { targetAct ->
        AniListPostComposerDialog(
            title = "Reply to ${targetAct.userName}",
            submitLabel = "REPLY",
            placeholder = "Write a formatted AniList reply…",
            initialText = draftsByActivity[targetAct.id].orEmpty(),
            viewerName = user?.name,
            viewerAvatar = user?.avatarUrl,
            onDismiss = { richReplyTarget = null },
            onSubmit = { text ->
                val created = withContext(Dispatchers.IO) {
                    AniListClient.postActivityReply(targetAct.id, text, anilistToken)
                }
                val existing = repliesByActivity[targetAct.id].orEmpty()
                repliesByActivity[targetAct.id] = (existing + created).distinctBy { it.id }
                draftsByActivity.remove(targetAct.id)
                expandedReplyActivityId = targetAct.id
            }
        )
    }

    deletePostCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deletePostCandidate = null },
            containerColor = CrunchySurface,
            title = {
                Text("Delete Post?", color = Color.White, fontWeight = FontWeight.Bold)
            },
            text = {
                Text("This will permanently delete your AniList status post.", color = MaruTextMuted)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val removing = target
                        deletePostCandidate = null
                        scope.launch {
                            try {
                                val deleted = withContext(Dispatchers.IO) {
                                    AniListClient.deleteActivity(removing.id, anilistToken)
                                }
                                if (deleted) {
                                    feed = feed.filterNot { it.id == removing.id }
                                    onActivityDeleted(removing.id)
                                } else {
                                    Toast.makeText(context, "Could not delete post.", Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                Toast.makeText(context, "Could not delete post.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.nanamiFocusHighlight(MaruDanger, cornerRadius = 6.dp)
                ) {
                    Text("Delete", color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deletePostCandidate = null },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                ) {
                    Text("Keep", color = Color.White)
                }
            }
        )
    }
}
