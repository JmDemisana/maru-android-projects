package io.maru.manime

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.util.Locale

// Exact Crunchyroll OLED Pitch Black & Vibrant Orange Palette matching Android + Tauri Desktop
val CrunchyOrange = Color(0xFFF47521)
val CrunchyOrangeBright = Color(0xFFFF8838)
val CrunchyTeal = Color(0xFF2ABDBB)
val CrunchyGold = Color(0xFFFAB818)
val CrunchyBgBlack = Color(0xFF08090C)
val CrunchySurface = Color(0xFF11131A)
val CrunchyCardBg = Color(0xFF171A23)
val CrunchyCardHover = Color(0xFF202431)
val CrunchyBorder = Color(0xFF252834)
val CrunchyRailBg = Color(0xFF0C0D12)

val MaruAccentGreen = Color(0xFF2ECC71)
val MaruDanger = Color(0xFFE74C3C)
val MaruTextStrong = Color(0xFFF7F8FC)
val MaruTextMuted = Color(0xFFA3A8B8)

private val NanamiColorScheme = darkColorScheme(
    primary = CrunchyOrange,
    onPrimary = Color.Black,
    secondary = CrunchyTeal,
    onSecondary = Color.Black,
    background = CrunchyBgBlack,
    onBackground = MaruTextStrong,
    surface = CrunchySurface,
    onSurface = MaruTextStrong,
    surfaceVariant = CrunchyCardBg,
    onSurfaceVariant = MaruTextMuted,
    outline = CrunchyBorder,
    error = MaruDanger,
    onError = Color.White
)

@Composable
fun MaruDesktopTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NanamiColorScheme,
        content = content
    )
}

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.pressableClick(
    enabled: Boolean = true,
    pressedScale: Float = 0.975f,
    hoverScale: Float = 1.015f,
    role: Role? = Role.Button,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            isPressed && enabled -> pressedScale
            isHovered && enabled -> hoverScale
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "desktop_press_scale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .then(
            if (onLongClick != null) {
                Modifier.combinedClickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    role = role,
                    onClick = onClick,
                    onLongClick = onLongClick
                )
            } else {
                Modifier.clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    role = role,
                    onClick = onClick
                )
            }
        )
}

@Composable
fun CrossfadeImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop
) {
    val platformContext = LocalPlatformContext.current
    val request = remember(model, platformContext) {
        ImageRequest.Builder(platformContext)
            .data(model)
            .crossfade(true)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier
    )
}

@Composable
fun CrunchyAdvisoryRow(
    advisory: ContentAdvisory,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val badgeBg = when (advisory.ageRating) {
        "18+" -> Color(0xFF3A1D22)
        "16+" -> Color(0xFF2B2E38)
        else -> Color(0xFF23262F)
    }
    val badgeBorder = when (advisory.ageRating) {
        "18+" -> Color(0xFFE05260)
        "16+" -> Color(0xFF494E5F)
        else -> CrunchyBorder
    }
    val badgeTextColor = if (advisory.ageRating == "18+") Color(0xFFFFB3BA) else Color(0xFFE6E8F0)

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = badgeBg,
            border = BorderStroke(1.dp, badgeBorder)
        ) {
            Text(
                text = advisory.ageRating,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.ExtraBold,
                color = badgeTextColor,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        if (advisory.warnings.isNotEmpty()) {
            Text(
                text = advisory.warningsText,
                fontSize = if (compact) 11.sp else 12.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFB8BCC8),
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(12.dp),
    border: Color = CrunchyBorder,
    background: Color = CrunchyCardBg,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = background,
        border = BorderStroke(1.dp, border)
    ) {
        content()
    }
}

@Composable
fun GlassSectionHeader(
    title: String,
    icon: ImageVector? = null,
    color: Color = CrunchyOrange,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
        }
        Text(
            text = title,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 19.sp,
            color = Color.White
        )
    }
}

@Composable
fun GlassFeatureRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaruTextStrong
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = MaruTextMuted,
                    lineHeight = 16.sp
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = CrunchyOrange,
                uncheckedThumbColor = MaruTextMuted,
                uncheckedTrackColor = CrunchySurface,
                uncheckedBorderColor = CrunchyBorder
            )
        )
    }
}

@Composable
fun WatchingCard(
    media: AnimeMedia,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val knownDubs by KnownDubRegistry.dubbedIds.collectAsState()
    val isDubbed = media.hasEnglishDub || media.mediaId in knownDubs
    val subOrDubLabel = if (isDubbed) "Dub | Sub" else "Subtitled"
    val totalEps = media.latestAiredEpisode ?: media.episodes ?: 0
    val rawFrac = if (totalEps > 0) (media.progress.toFloat() / totalEps).coerceIn(0f, 1f) else 0f
    val progressFrac by animateFloatAsState(
        targetValue = rawFrac,
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "watch_progress"
    )

    Column(
        modifier = modifier
            .width(166.dp)
            .pressableClick(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(CrunchyCardBg)
        ) {
            CrossfadeImage(
                model = media.coverUrl,
                contentDescription = media.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0x22000000), Color(0xCC000000))
                        )
                    )
            )
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color(0xE0000000),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            ) {
                val nextEp = (media.progress + 1).coerceAtMost(if (totalEps > 0) totalEps else Int.MAX_VALUE)
                Text(
                    text = if (media.progress > 0) "NEXT E$nextEp" else "START E1",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color(0xFF282A32))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFrac)
                        .fillMaxHeight()
                        .background(CrunchyOrange)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = media.title,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(3.dp))

        Text(
            text = if (totalEps > 0) "$subOrDubLabel • Ep ${media.progress}/$totalEps"
            else if (media.progress > 0) "$subOrDubLabel • Ep ${media.progress}"
            else subOrDubLabel,
            fontSize = 11.5.sp,
            color = if (isDubbed) CrunchyTeal else MaruTextMuted,
            lineHeight = 15.sp
        )
    }
}

@Composable
fun PosterCard(
    media: AnimeMedia,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitleOverride: String? = null,
    watched: Boolean = false,
    onLongClick: (() -> Unit)? = null
) {
    val knownDubs by KnownDubRegistry.dubbedIds.collectAsState()
    val isDubbed = media.hasEnglishDub || media.mediaId in knownDubs

    val subtitleText = remember(media, subtitleOverride, isDubbed) {
        if (subtitleOverride != null) {
            subtitleOverride
        } else {
            val parts = mutableListOf<String>()
            parts += if (isDubbed) "Dub | Sub" else "Subtitled"
            val scoreVal = media.score
            if (scoreVal != null && scoreVal > 0.0) {
                val formattedScore = if (scoreVal % 1.0 == 0.0) "${scoreVal.toInt()}*"
                else String.format(Locale.US, "%.1f*", scoreVal)
                parts += formattedScore
            } else if (media.averageScore != null && media.averageScore > 0) {
                parts += String.format(Locale.US, "%.1f*", media.averageScore / 10.0)
            }
            val seasonName = media.season?.lowercase()?.replaceFirstChar { it.uppercase() }
            val yearVal = media.seasonYear ?: media.startDateYear
            if (seasonName != null && yearVal != null && yearVal > 0) {
                parts += "$seasonName $yearVal"
            } else if (yearVal != null && yearVal > 0) {
                parts += "$yearVal"
            }
            parts.joinToString(" • ")
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pressableClick(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(CrunchyCardBg)
        ) {
            CrossfadeImage(
                model = media.coverUrl,
                contentDescription = media.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (watched) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xD8000000),
                    border = BorderStroke(1.dp, CrunchyTeal),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(22.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = "Watched",
                            tint = CrunchyTeal,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = media.title,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(3.dp))

        Text(
            text = subtitleText,
            fontSize = 11.5.sp,
            color = if (isDubbed && subtitleOverride == null) CrunchyTeal else MaruTextMuted,
            lineHeight = 15.sp,
            maxLines = 2
        )
    }
}
