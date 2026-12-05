package com.lumen.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumen.android.R
import com.lumen.android.playback.SleepTimer
import kotlinx.coroutines.delay

/** The time left on the sleep timer, ticking each second; null when it's off. */
@Composable
internal fun sleepTimeLeft(): Long? {
    val running by SleepTimer.running.collectAsState()
    val r = running ?: return null
    var left by remember(r) { mutableLongStateOf(SleepTimer.leftMs(r)) }
    LaunchedEffect(r) {
        while (true) {
            left = SleepTimer.leftMs(r)
            delay(1000 - left % 1000 + 5)
        }
    }
    return left
}

/** "Pauses in 12:34" with a moon, under Now Playing's top bar while the timer runs. */
@Composable
internal fun SleepTimerChip(leftMs: Long, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_moon), contentDescription = null, tint = LumenAccent, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text("Pauses in ${SleepTimer.formatLeft(leftMs)}", color = LumenAccent, fontSize = 12.sp)
    }
}

/** Pick 15 min, 30 min, an hour or any other length, or turn the timer off. */
@Composable
internal fun SleepTimerDialog(onDone: () -> Unit) {
    val running by SleepTimer.running.collectAsState()
    val left = sleepTimeLeft()
    var custom by remember { mutableStateOf("") }
    val parsed = SleepTimer.parseMinutes(custom)
    fun start(minutes: Int) {
        SleepTimer.start(minutes)
        onDone()
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Sleep timer", color = LumenFg) },
        text = {
            Column {
                Text(
                    if (left != null) "Pauses in ${SleepTimer.formatLeft(left)}" else "Pause the music after…",
                    color = if (left != null) LumenAccent else LumenDim,
                    fontSize = 14.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SleepTimer.PRESETS.forEach { (minutes, label) ->
                        FilterChip(
                            selected = running?.minutes == minutes,
                            onClick = { start(minutes) },
                            label = { Text(label, fontSize = 13.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = LumenAccent,
                                selectedLabelColor = LumenOnAccent,
                                labelColor = LumenFg,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it },
                    label = { Text("Custom") },
                    placeholder = { Text("Minutes, or 1h30") },
                    singleLine = true,
                    isError = custom.isNotBlank() && parsed == null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { parsed?.let(::start) }),
                    colors = editorFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = parsed != null, onClick = { parsed?.let(::start) }) {
                Text("Start", color = if (parsed != null) LumenAccent else LumenDim)
            }
        },
        dismissButton = {
            if (running != null) {
                TextButton(onClick = {
                    SleepTimer.stop()
                    onDone()
                }) { Text("Turn off", color = LumenDim) }
            } else {
                TextButton(onClick = onDone) { Text("Cancel", color = LumenDim) }
            }
        },
        containerColor = LumenBg2,
    )
}
