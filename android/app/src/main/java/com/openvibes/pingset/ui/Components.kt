package com.openvibes.pingset.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.avatarColorFor
import com.openvibes.pingset.data.initials

val LocalStore = staticCompositionLocalOf<PingsetStore> { error("PingsetStore not provided") }

/** Image request with a stable cache key (media id / avatar path) so expiring signed URLs still hit the cache. */
@Composable
fun rememberImageRequest(url: String?, cacheKey: String?): ImageRequest {
    val ctx = LocalContext.current
    return remember(url, cacheKey) {
        ImageRequest.Builder(ctx).data(url).apply {
            if (cacheKey != null) {
                memoryCacheKey(cacheKey)
                diskCacheKey(cacheKey)
            }
        }.build()
    }
}

fun avatarKey(url: String?) = url?.substringBefore('?')

@Composable
fun Avatar(name: String, seed: String, url: String?, size: Dp = 44.dp, online: Boolean? = null, modifier: Modifier = Modifier) {
    val store = LocalStore.current
    Box(modifier.size(size)) {
        Box(
            Modifier.size(size).clip(CircleShape).background(Color(avatarColorFor(seed.ifEmpty { name }))),
            contentAlignment = Alignment.Center,
        ) {
            Text(initials(name), color = Color.White, fontSize = (size.value * 0.36f).sp, fontWeight = FontWeight.SemiBold)
            if (!url.isNullOrBlank()) {
                AsyncImage(
                    model = rememberImageRequest(store.abs(url), avatarKey(url)),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size).clip(CircleShape),
                )
            }
        }
        if (online != null) {
            val dot = (size.value * 0.27f).coerceAtLeast(9f).dp
            Box(
                Modifier.align(Alignment.BottomEnd).size(dot + 3.dp).clip(CircleShape).background(ping.bg),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(dot).clip(CircleShape).background(if (online) ping.success else ping.muted.copy(alpha = 0.5f)))
            }
        }
    }
}

@Composable
fun TopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().background(ping.bg).windowInsetsPadding(WindowInsets.statusBars).height(56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = ping.text) }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = ping.text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = ping.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

@Composable
fun Hairline(modifier: Modifier = Modifier) = HorizontalDivider(modifier, thickness = 1.dp, color = ping.border)

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), color = ping.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
fun SettingRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    danger: Boolean = false,
    trailing: @Composable (() -> Unit)? = null,
) {
    val compact = LocalCompact.current
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (danger) ping.danger else ping.muted, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = if (danger) ping.danger else ping.text, fontSize = 16.sp)
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = ping.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 1.dp))
        }
        if (trailing != null) trailing()
        else if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, tint = ping.muted.copy(alpha = 0.6f), modifier = Modifier.size(20.dp))
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String? = null, checked: Boolean, icon: ImageVector? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingRow(
        icon = icon, title = title, subtitle = subtitle,
        onClick = if (enabled) ({ onChange(!checked) }) else null,
        trailing = {
            Switch(
                checked = checked, onCheckedChange = if (enabled) onChange else null, enabled = enabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ping.onAccent, checkedTrackColor = ping.accent,
                    uncheckedThumbColor = ping.muted, uncheckedTrackColor = ping.elevated, uncheckedBorderColor = ping.border,
                ),
            )
        },
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(ping.accentSoft), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = ping.accent, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, color = ping.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(text, color = ping.muted, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)?, modifier: Modifier = Modifier) {
    EmptyState(Icons.Rounded.ErrorOutline, "Something went wrong", message, modifier) {
        if (onRetry != null) PrimaryButton("Try again", onClick = onRetry)
    }
}

@Composable
fun LoadingBox(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = ping.accent, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled && !loading, modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(9.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = ping.accent, contentColor = ping.onAccent,
            disabledContainerColor = ping.accent.copy(alpha = 0.35f), disabledContentColor = ping.onAccent.copy(alpha = 0.6f),
        ),
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(20.dp), color = ping.onAccent, strokeWidth = 2.dp)
        else Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.height(44.dp), shape = RoundedCornerShape(9.dp),
        border = BorderStroke(1.dp, if (danger) ping.danger.copy(alpha = 0.6f) else ping.border),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) ping.danger else ping.text),
    ) { Text(text, fontSize = 14.sp) }
}

@Composable
fun PingField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    singleLine: Boolean = true,
    keyboard: androidx.compose.ui.text.input.KeyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onDone: (() -> Unit)? = null,
    enabled: Boolean = true,
    placeholder: String? = null,
    minLines: Int = 1,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    OutlinedTextField(
        value = value, onValueChange = onValueChange, modifier = modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = singleLine, minLines = minLines, enabled = enabled,
        placeholder = if (placeholder != null) ({ Text(placeholder, color = ping.muted.copy(alpha = 0.7f)) }) else null,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (password) androidx.compose.ui.text.input.KeyboardType.Password else keyboard,
            imeAction = imeAction,
            autoCorrectEnabled = !password && keyboard == androidx.compose.ui.text.input.KeyboardType.Text,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }, onGo = { onDone?.invoke() }, onSend = { onDone?.invoke() }),
        shape = RoundedCornerShape(9.dp),
        leadingIcon = leading, trailingIcon = trailing,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = ping.accent, unfocusedBorderColor = ping.border,
            focusedLabelColor = ping.accent, unfocusedLabelColor = ping.muted,
            focusedTextColor = ping.text, unfocusedTextColor = ping.text, cursorColor = ping.accent,
            focusedContainerColor = ping.surface, unfocusedContainerColor = ping.surface,
            disabledBorderColor = ping.border, disabledTextColor = ping.muted, disabledLabelColor = ping.muted,
        ),
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    danger: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ping.elevated,
        title = { Text(title, color = ping.text, fontWeight = FontWeight.SemiBold) },
        text = { Text(text, color = ping.muted) },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirm, color = if (danger) ping.danger else ping.accent, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = ping.muted) } },
    )
}

@Composable
fun Badge(count: Int, modifier: Modifier = Modifier, muted: Boolean = false) {
    Box(
        modifier.height(20.dp).defaultMinSize(minWidth = 20.dp).clip(RoundedCornerShape(10.dp)).background(if (muted) ping.muted.copy(alpha = 0.4f) else ping.accent).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (count > 99) "99+" else count.toString(), color = if (muted) ping.text else ping.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, color: Color = ping.accent) {
    Text(
        text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/** A thin strip under the top bar when the live connection is down. */
@Composable
fun ConnectionBanner(status: com.openvibes.pingset.data.WsStatus) {
    if (status == com.openvibes.pingset.data.WsStatus.Open) return
    Row(
        Modifier.fillMaxWidth().background(ping.warning.copy(alpha = 0.16f)).padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(12.dp), color = ping.warning, strokeWidth = 1.5.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            if (status == com.openvibes.pingset.data.WsStatus.Connecting) "Connecting…" else "Offline — reconnecting",
            color = ping.warning, fontSize = 12.sp,
        )
    }
}

@Composable
fun PaddedScroll(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().background(ping.bg)) { content() }
}

val ScreenPadding = PaddingValues(horizontal = 16.dp)

/** Tiny preview of a theme: a surface strip with an incoming and an outgoing bubble. */
@Composable
fun PaletteSwatch(p: PingColors) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(p.surface).padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.width(34.dp).height(10.dp).clip(RoundedCornerShape(5.dp)).background(p.bubbleOther))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(Modifier.width(34.dp).height(10.dp).clip(RoundedCornerShape(5.dp)).background(p.bubbleOwn))
        }
        Box(Modifier.width(18.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(p.accent))
    }
}
