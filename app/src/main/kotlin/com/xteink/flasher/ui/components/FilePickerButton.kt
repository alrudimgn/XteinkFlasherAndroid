package com.xteink.flasher.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun FilePickerButton(
    label: String,
    selectedFileName: String?,
    onFilePicked: (Uri) -> Unit,
    modifier: Modifier = Modifier,
    mimeType: String = "application/octet-stream"
) {
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        uri?.let { onFilePicked(it) }
    }

    OutlinedButton(
        onClick = { launcher.launch(arrayOf(mimeType, "*/*")) },
        modifier = modifier
    ) {
        Icon(Icons.Default.FolderOpen, contentDescription = null)
        Text(
            text = if (selectedFileName != null) " $selectedFileName" else " $label",
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}

@Composable
fun FileSaveButton(
    label: String,
    suggestedName: String,
    onFileCreated: (Uri) -> Unit,
    modifier: Modifier = Modifier
) {
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        uri?.let { onFileCreated(it) }
    }

    OutlinedButton(
        onClick = { launcher.launch(suggestedName) },
        modifier = modifier
    ) {
        Text(label)
    }
}
