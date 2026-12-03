package io.maru.manime.screens

import android.widget.Toast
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.maru.manime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

@Composable
fun AniListPostComposerDialog(
    title: String = "New AniList Post",
    submitLabel: String = "POST",
    placeholder: String = "Write your AniList update, review, or anime thoughts…",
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
    var previewMode by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .background(CrunchyBgBlack)
                .windowInsetsPadding(WindowInsets.safeDrawing),
            color = CrunchyBgBlack
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CrunchySurface)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(
                            onClick = { if (!isSubmitting) onDismiss() },
                            enabled = !isSubmitting
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close composer", tint = Color.White)
                        }
                        Column {
                            Text(
                                text = title,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                            if (!viewerName.isNullOrBlank()) {
                                Text(
                                    text = "Posting as @$viewerName",
                                    fontSize = 11.sp,
                                    color = MaruTextMuted
                                )
                            }
                        }
                    }

                    Button(
                        onClick = {
                            val trimmed = draft.text.trim()
                            if (trimmed.isEmpty() || isSubmitting) return@Button
                            isSubmitting = true
                            scope.launch {
                                try {
                                    onSubmit(trimmed)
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
                        enabled = draft.text.isNotBlank() && !isSubmitting,
                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                color = Color.Black,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(15.dp)
                            )
                        } else {
                            Text(submitLabel, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                        }
                    }
                }

                HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

                // Write / Preview toggle + character counter
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(false to "Write", true to "Preview").forEach { (isPrev, lbl) ->
                            val selected = previewMode == isPrev
                            Surface(
                                onClick = { previewMode = isPrev },
                                shape = RoundedCornerShape(6.dp),
                                color = if (selected) CrunchyOrange else CrunchyCardBg,
                                border = BorderStroke(1.dp, if (selected) CrunchyOrange else CrunchyBorder)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isPrev) Icons.Default.Visibility else Icons.Default.Edit,
                                        contentDescription = null,
                                        tint = if (selected) Color.Black else Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = lbl,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = if (selected) Color.Black else Color.White
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "${draft.text.length} chars",
                        fontSize = 11.5.sp,
                        color = MaruTextMuted
                    )
                }

                // AniList Markdown Formatting Toolbar (Write mode)
                if (!previewMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 10.dp),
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
                                color = CrunchySurface,
                                border = BorderStroke(1.dp, CrunchyBorder)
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

                // Main Content: Multi-line Editor or Live Rendered Preview
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                ) {
                    if (!previewMode) {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            placeholder = {
                                Text(
                                    text = placeholder,
                                    fontSize = 13.5.sp,
                                    color = MaruTextMuted
                                )
                            },
                            modifier = Modifier.fillMaxSize(),
                            shape = RoundedCornerShape(8.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = CrunchySurface,
                                unfocusedContainerColor = CrunchySurface,
                                focusedBorderColor = CrunchyOrange,
                                unfocusedBorderColor = CrunchyBorder,
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                cursorColor = CrunchyOrange
                            )
                        )
                    } else {
                        GlassCard(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (!viewerAvatar.isNullOrBlank()) {
                                        CrossfadeImage(
                                            model = viewerAvatar,
                                            contentDescription = viewerName,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .border(BorderStroke(1.dp, CrunchyOrange), CircleShape)
                                        )
                                    } else {
                                        Surface(shape = CircleShape, color = CrunchyCardBg, modifier = Modifier.size(34.dp)) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(Icons.Default.Person, contentDescription = null, tint = MaruTextMuted, modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }
                                    Column {
                                        Text(
                                            text = viewerName?.ifBlank { "Preview" } ?: "Preview",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Live AniList Markdown Preview",
                                            fontSize = 11.sp,
                                            color = CrunchyTeal
                                        )
                                    }
                                }

                                HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

                                if (draft.text.isBlank()) {
                                    Text(
                                        text = "Nothing written yet. Switch back to Write to compose your post.",
                                        fontSize = 13.sp,
                                        color = MaruTextMuted
                                    )
                                } else {
                                    AniListMarkdownText(markdown = draft.text)
                                }
                            }
                        }
                    }
                }

                // Helpful AniList Markdown footer hint
                Text(
                    text = "AniList Markdown: **bold** · *italic* · ~!spoiler!~ · ~~~center~~~ · img220(url) · youtube(id) · @user",
                    fontSize = 11.sp,
                    color = MaruTextMuted,
                    lineHeight = 15.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CrunchySurface)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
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

    GlassCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                            .clickable { onUserClick(act.userName) }
                    )
                } else {
                    Surface(
                        shape = CircleShape,
                        color = CrunchyCardBg,
                        modifier = Modifier
                            .size(38.dp)
                            .clickable { onUserClick(act.userName) }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Person, contentDescription = null, tint = MaruTextMuted)
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = act.userName,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onUserClick(act.userName) }
                        )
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
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Delete post",
                                    tint = MaruTextMuted,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .clickable { onDeleteOwnPost?.invoke() }
                                )
                            }
                        }
                    }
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
                    modifier = Modifier.fillMaxWidth()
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
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(enabled = !isLikePending && anilistToken.isNotBlank()) { onToggleLike() }
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 6.dp),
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
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { onToggleReplies() }
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 6.dp),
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
                                            modifier = Modifier.clickable { onUserClick(rep.userName) }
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
                        Text("Couldn't load replies.", color = MaruTextMuted, fontSize = 12.sp)
                        TextButton(onClick = onRetryReplies) {
                            Text("Try again", color = CrunchyOrange)
                        }
                    }

                    if (anilistToken.isNotBlank()) {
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
                                modifier = Modifier.weight(1f),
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
    onBack: () -> Unit,
    onAnimeClick: (AnimeMedia) -> Unit,
    onUserClick: (String) -> Unit,
    onActivityPosted: (AniListActivity) -> Unit = {},
    onActivityDeleted: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val knownDubIds by KnownDubRegistry.dubbedIds.collectAsState()

    var selectedScope by rememberSaveable { mutableStateOf(SocialFeedScope.FOLLOWING) }
    var selectedType by rememberSaveable { mutableStateOf(SocialActivityTypeFilter.ALL) }
    var page by remember { mutableIntStateOf(1) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var feed by remember { mutableStateOf<List<AniListActivity>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }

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

    androidx.activity.compose.BackHandler { onBack() }

    LaunchedEffect(selectedScope, selectedType, anilistToken, reloadNonce) {
        isLoading = true
        loadFailed = false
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
        } catch (_: Exception) {
            loadFailed = true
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        // Top Header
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
                IconButton(onClick = onBack) {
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
                    enabled = !isLoading
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh social feed", tint = Color.White)
                }
                if (anilistToken.isNotBlank()) {
                    Button(
                        onClick = { showPostComposer = true },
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

        // Scope & Type Filters
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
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
                    border = BorderStroke(1.dp, if (active) CrunchyOrange else CrunchyBorder)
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
                    border = BorderStroke(1.dp, if (active) CrunchyTeal else CrunchyBorder)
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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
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
                        modifier = Modifier.fillMaxWidth()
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
                            .padding(vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Couldn't load AniList Social right now.", color = MaruTextMuted, fontSize = 13.sp)
                        Button(
                            onClick = { reloadNonce++ },
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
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

            items(visibleFeed, key = { "social_act_${it.id}" }) { act ->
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
                    onUserClick = onUserClick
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
                                if (isLoadingMore) return@OutlinedButton
                                isLoadingMore = true
                                val nextPage = page + 1
                                scope.launch {
                                    try {
                                        val more = withContext(Dispatchers.IO) {
                                            AniListClient.getActivities(
                                                page = nextPage,
                                                perPage = 25,
                                                isFollowing = selectedScope.isFollowing,
                                                token = anilistToken.ifBlank { null },
                                                typeFilter = selectedType.apiValue
                                            )
                                        }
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
                    }
                ) {
                    Text("Delete", color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletePostCandidate = null }) {
                    Text("Keep", color = Color.White)
                }
            }
        )
    }
}
