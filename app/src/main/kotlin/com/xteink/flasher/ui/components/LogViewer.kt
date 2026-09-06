package com.xteink.flasher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import android.widget.Toast
import com.xteink.flasher.ui.theme.LocalLogColors
import com.xteink.flasher.ui.theme.MonospaceTypography
import com.xteink.flasher.util.Logger

@Composable
fun LogViewer(
    entries: List<Logger.Entry>,
    modifier: Modifier = Modifier,
    onClear: () -> Unit = {}
) {
    val listState = rememberLazyListState()
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val logText = remember(entries) {
        entries.joinToString(separator = "\n") { entry ->
            "${entry.timestamp} ${entry.message}"
        }
    }

    // Auto-scroll to bottom
    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) {
            listState.animateScrollToItem(entries.size - 1)
        }
    }

    val logColors = LocalLogColors.current

    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                enabled = entries.isNotEmpty(),
                onClick = {
                    clipboardManager.setText(AnnotatedString(logText))
                    Toast.makeText(context, "Log copied", Toast.LENGTH_SHORT).show()
                }
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy")
            }
            TextButton(onClick = onClear) {
                Text("Clear")
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(logColors.background, RoundedCornerShape(8.dp))
                .padding(8.dp)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize()
            ) {
                items(entries) { entry ->
                    val color = when (entry.level) {
                        Logger.Level.INFO -> logColors.info
                        Logger.Level.OK -> logColors.ok
                        Logger.Level.WARN -> logColors.warn
                        Logger.Level.ERROR -> logColors.error
                    }
                    Text(
                        text = "${entry.timestamp} ${entry.message}",
                        style = MonospaceTypography,
                        color = color
                    )
                }
            }
        }
    }
}
