package app.lucy.ui

import android.content.ActivityNotFoundException
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lucy.R
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.formatTime
import app.lucy.core.isFull
import app.lucy.core.isMissing
import androidx.compose.material3.AlertDialog
import app.lucy.core.quality

@Composable
fun Label(text: String, style: TextStyle = Type.body, color: Color = Ink.text, modifier: Modifier = Modifier, lines: Int = 1) =
    Text(text, modifier, color = color, style = style, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun Glyph(@DrawableRes id: Int, tint: Color = Ink.text, size: Dp = 22.dp, modifier: Modifier = Modifier) =
    Icon(painterResource(id), null, modifier.size(size), tint = tint)

/** 48 dp touch target around an icon. */
@Composable
fun IconAction(@DrawableRes id: Int, name: String, tint: Color = Ink.text, size: Dp = 22.dp, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClickLabel = name, onClick = onClick).alpha(if (enabled) 1f else 0.35f),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(id), name, Modifier.size(size), tint = tint) }
}

@Composable
fun MainButton(text: String, @DrawableRes icon: Int? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val a = LocalAccent.current
    Row(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(a.color).alpha(if (enabled) 1f else 0.5f).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Glyph(icon, a.ink, 19.dp)
        Label(text, Type.row, a.ink)
    }
}

@Composable
fun QuietButton(text: String, @DrawableRes icon: Int? = null, modifier: Modifier = Modifier, tint: Color = Ink.text, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, Ink.line, RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Glyph(icon, tint, 18.dp)
        Label(text, Type.row, tint)
    }
}

@Composable
fun Choice(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val a = LocalAccent.current
    val back by animateColorAsState(if (selected) a.color else Ink.raised, label = "choice")
    Box(
        modifier.defaultMinSize(minHeight = 40.dp).clip(RoundedCornerShape(10.dp)).background(back).selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Label(text, Type.body, if (selected) a.ink else Ink.text) }
}

@Composable
fun <T> Choices(items: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in items) Choice(label(i), i == selected) { onPick(i) }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, note: String? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 26.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics { heading() }) {
            Label(text, Type.title)
            if (note != null) Label(note, Type.small, Ink.faint, Modifier.padding(top = 3.dp), lines = 2)
        }
        trailing()
    }
}

@Composable
fun SwitchRow(title: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val a = LocalAccent.current
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!on) }.padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Label(title, Type.row)
            Label(note, Type.small, Ink.faint, Modifier.padding(top = 2.dp), lines = 3)
        }
        Switch(on, null, colors = SwitchDefaults.colors(checkedThumbColor = a.ink, checkedTrackColor = a.color, uncheckedThumbColor = Ink.soft, uncheckedTrackColor = Ink.raised, uncheckedBorderColor = Ink.line))
    }
}

@Composable
fun Field(value: String, hint: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, action: ImeAction = ImeAction.Search, lines: Int = 1, onSubmit: () -> Unit = {}, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Row(
        modifier.fillMaxWidth().heightIn(min = 50.dp).clip(RoundedCornerShape(12.dp)).background(Ink.raised).padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Glyph(icon, Ink.faint, 19.dp); Spacer(Modifier.width(10.dp)) }
        Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
            if (value.isEmpty()) Label(hint, Type.row, Ink.faint)
            BasicTextField(
                value, onChange, Modifier.fillMaxWidth(), textStyle = Type.row.copy(color = Ink.text), cursorBrush = SolidColor(accent), singleLine = lines == 1, maxLines = lines,
                keyboardOptions = KeyboardOptions(imeAction = if (lines == 1) action else ImeAction.Default),
                keyboardActions = KeyboardActions { focus.clearFocus(); onSubmit() },
            )
        }
        if (value.isNotEmpty()) IconAction(R.drawable.ic_x, "Clear", Ink.soft, 18.dp) { onChange("") } else Spacer(Modifier.width(12.dp))
    }
}

/** One song. Tap plays it in the context of its list, long press or the dots open its menu. */
@Composable
fun TrackRow(track: Track, playing: Boolean, modifier: Modifier = Modifier, number: Int? = null, playlistId: String? = null, extra: @Composable RowScope.() -> Unit = {}, background: Boolean = false, onPlay: () -> Unit) {
    val model = LocalModel.current
    val menu = { model.sheet = Sheet.TrackMenu(track, playlistId) }
    val picked = if (model.tab == Tab.LIBRARY && !model.playerOpen) model.picked else null
    val on = picked != null && track.id in picked
    val tap = when { picked != null -> { { model.pick(track.id) } }; track.isMissing -> { { model.app.message("The file of this song isn't on this phone. Copy it here, then tap Find music on this phone.") } }; else -> onPlay }
    Row(
        modifier.fillMaxWidth().background(if (on) Ink.raised else Color.Transparent).combinedClickable(onClickLabel = if (picked != null) "Select" else "Play", onLongClick = if (picked != null) tap else menu, onLongClickLabel = "More", onClick = tap).alpha(if (track.isMissing) 0.55f else 1f).padding(start = 20.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) Label("$number", Type.mono, if (playing) accent else Ink.faint, Modifier.width(30.dp))
        else { Cover(track, Modifier.size(46.dp), 6.dp); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Label(track.title, Type.row, if (playing) accent else Ink.text)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (track.kind == TrackKind.REMOTE && track.uri != null) Glyph(R.drawable.ic_check, accent, 13.dp, Modifier.padding(end = 4.dp))
                Label(track.artist, Type.small, Ink.soft, Modifier.weight(1f, fill = false))
                Label(if (track.isMissing) "  Not on this phone" else if (track.isFull && track.kind != TrackKind.REMOTE) "  ${quality(track)}" else "  ${formatTime(track.duration)}", Type.mono, Ink.faint)
            }
            if (background) Label("Plays in background", Type.small, accent, Modifier.padding(top = 2.dp))
        }
        if (picked != null) { Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Glyph(if (on) R.drawable.ic_circle_check else R.drawable.ic_circle, if (on) accent else Ink.faint) }; return@Row }
        extra()
        IconAction(R.drawable.ic_ellipsis_vertical, "More for ${track.title}", Ink.faint, 19.dp, onClick = menu)
    }
}

/** For the few things that can't be taken back. */
@Composable
fun Ask(title: String, body: String, yes: String, close: () -> Unit, act: () -> Unit) = AlertDialog(
    onDismissRequest = close, containerColor = Ink.surface,
    title = { Label(title, Type.title, lines = 3) }, text = { Label(body, Type.body, Ink.soft, lines = 5) },
    confirmButton = { MainButton(yes) { close(); act() } }, dismissButton = { QuietButton("Cancel", onClick = close) },
)

@Composable
fun Empty(title: String, body: String, @DrawableRes icon: Int, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 36.dp)) {
        Glyph(icon, accent, 26.dp)
        Spacer(Modifier.height(14.dp))
        Label(title, Type.title, lines = 3)
        Label(body, Type.body, Ink.soft, Modifier.padding(top = 6.dp, bottom = 18.dp), lines = 8)
        action()
    }
}

/** Tap area without a ripple, for large surfaces. */
@Composable
fun Modifier.quietClick(label: String, onClick: () -> Unit) =
    clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = label, role = Role.Button, onClick = onClick)

/** The same, with something else on a long press. */
@Composable
fun Modifier.quietClick(label: String, holdLabel: String, onHold: () -> Unit, onClick: () -> Unit) =
    combinedClickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = label, role = Role.Button, onLongClickLabel = holdLabel, onLongClick = onHold, onClick = onClick)

@Composable
fun Modifier.softClick(onClick: () -> Unit) = clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 28.dp), role = Role.Button, onClick = onClick)

/** Opens Android's file picker. A few phones have none, or it was switched off. */
fun <T> ActivityResultLauncher<T>.ask(model: LucyModel, input: T) = try { launch(input) } catch (_: ActivityNotFoundException) { model.app.message("The Files app is missing or switched off on this phone") }
