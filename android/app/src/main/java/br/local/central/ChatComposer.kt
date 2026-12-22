package br.local.central

import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun ChatComposer(state: CentralState, item: InboxItem, central: Central) {
    val text = state.drafts[item.id].orEmpty()
    val reply = state.reply?.takeIf { it.itemId == item.id }
    val blocked = when {
        state.reply?.unresolved == true && reply == null -> R.string.chat_other_pending
        state.connection != Connection.Connected || state.sources[Source.Teams] != "ready" -> R.string.chat_draft_only
        else -> null
    }
    val enabled = text.isNotBlank() && !state.sending && !state.pairingBusy && state.detail?.loading != true &&
        blocked == null && reply?.unresolved != true
    val delivery = reply?.result?.delivery
    var confirmed by remember { mutableStateOf(false) }
    var previous by remember { mutableStateOf(delivery) }
    val haptics = LocalHapticFeedback.current
    val activity = LocalActivity.current
    LaunchedEffect(delivery) {
        confirmed = delivery == Delivery.Sent && previous != Delivery.Sent
        // The phone may be out of sight by the time Teams answers.
        if (confirmed) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        else if (delivery == Delivery.Failed && previous == Delivery.Pending) haptics.performHapticFeedback(HapticFeedbackType.Reject)
        previous = delivery
        if (confirmed) {
            delay(1500)
            confirmed = false
        }
    }
    val colors = MaterialTheme.colorScheme
    val input = remember { MutableInteractionSource() }
    val focused by input.collectIsFocusedAsState()
    val button = remember { MutableInteractionSource() }
    val pressed by button.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.96f else 1f, tween(120, easing = CentralEase))
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        ReplyStatus(reply, blocked.takeUnless { it == R.string.chat_draft_only && text.isBlank() }, state.connection == Connection.Connected) { central.dismissUncertain(item.id) }
        Surface(shape = RoundedCornerShape(28.dp), color = colors.surface,
            border = BorderStroke(1.dp, if (focused) colors.outline else colors.outlineVariant)) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.Bottom) {
                BasicTextField(value = text, onValueChange = { central.draft(item, it) },
                    modifier = Modifier.weight(1f).padding(end = 8.dp).heightIn(min = 48.dp),
                    interactionSource = input, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary), maxLines = 5,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    decorationBox = { field ->
                        Box(Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                            if (text.isEmpty()) Text(stringResource(R.string.message), color = colors.onSurfaceVariant)
                            field()
                        }
                    })
                val action = when {
                    delivery == Delivery.Pending -> R.string.sending
                    confirmed && text.isEmpty() -> R.string.reply_sent
                    else -> R.string.send
                }
                val label = stringResource(action)
                FilledIconButton({ if (activity != null) central.sendReply(activity, item) }, enabled = enabled, interactionSource = button,
                    modifier = Modifier.size(48.dp).graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                    }.semantics {
                        contentDescription = label
                        liveRegion = LiveRegionMode.Polite
                    }) {
                    // Keep the button footprint fixed throughout delivery.
                    Crossfade(action, animationSpec = tween(140, easing = CentralEase)) { status ->
                        when (status) {
                            R.string.sending -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            R.string.reply_sent -> Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_check),
                                null, tint = colors.onSurface)
                            else -> Glyph(R.drawable.ic_send)
                        }
                    }
                }
            }
        }
        if (text.length >= DraftLimit - 200) Text(stringResource(R.string.chat_length, text.length, DraftLimit),
            Modifier.align(Alignment.End).padding(end = 12.dp, top = 4.dp), style = MaterialTheme.typography.labelMedium,
            color = if (text.length == DraftLimit) colors.primary else colors.onSurfaceVariant)
    }
}

@Composable
private fun ReplyStatus(reply: ReplyView?, blocked: Int?, connected: Boolean, discard: () -> Unit) {
    var confirm by remember(reply?.result?.delivery, connected) { mutableStateOf(false) }
    val delivery = reply?.result?.delivery
    val label = when (delivery) {
        Delivery.Pending -> reply.message
        Delivery.Uncertain -> reply.message ?: R.string.reply_uncertain
        Delivery.Failed -> reply.message ?: R.string.reply_failed
        else -> blocked
    }
    if (label != null) Text(stringResource(label),
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (delivery == Delivery.Uncertain && connected) {
        TextButton({ confirm = true }) { Text(stringResource(R.string.reply_allow_retry)) }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.reply_uncertain_title)) },
            text = { Text(stringResource(R.string.reply_uncertain_body)) },
            confirmButton = {
                TextButton({ confirm = false; discard() }) { Text(stringResource(R.string.reply_checked)) }
            },
            dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.reply_wait)) } },
        )
    }
}
