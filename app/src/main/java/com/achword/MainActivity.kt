package com.achword

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AchWordScreen() }
    }
}

@androidx.compose.runtime.Composable
private fun AchWordScreen() {
    val context = LocalContext.current
    var session by remember { mutableStateOf<DocxEditSession?>(null) }
    val edited = remember { mutableStateListOf<TextBoxEntry>() }
    var fileName by remember { mutableStateOf("No document selected") }
    var status by remember { mutableStateOf("Open a .docx file to find its floating text boxes.") }
    var exportedUri by remember { mutableStateOf<Uri?>(null) }

    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val parsed = DocxTextBoxEditor.open(bytes)
                session = parsed
                edited.clear()
                edited.addAll(parsed.boxes)
                fileName = uri.lastPathSegment ?: "Selected DOCX"
                exportedUri = null
                status = if (parsed.boxes.isEmpty()) {
                    "No floating Word text boxes were found. Only actual text-box shapes are supported."
                } else {
                    "Found ${parsed.boxes.size} floating text box(es). Edit their text below."
                }
            }.onFailure { status = "Could not open this DOCX: ${it.message}" }
        }
    }

    val saveDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    ) { uri ->
        if (uri != null) {
            runCatching {
                val current = session ?: error("Open a document first")
                val output = DocxTextBoxEditor.write(current, edited.toList())
                context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(output) }
                exportedUri = uri
                status = "Saved edited DOCX. Open it in Word or another compatible editor to review and print."
            }.onFailure { status = "Save failed: ${it.message}" }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text("AchWord", style = MaterialTheme.typography.headlineLarge)
            Text("Edit floating text boxes in Word documents", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            Button(onClick = { openDocument.launch(arrayOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/zip")) }) {
                Text("Open DOCX")
            }
            Text(fileName, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            Text(status, modifier = Modifier.padding(vertical = 12.dp))
            if (edited.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Floating text boxes", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { saveDocument.launch("edited-${System.currentTimeMillis()}.docx") }) {
                        Text("Save edited DOCX")
                    }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(edited, key = { it.id }) { box ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text("Text box ${box.id + 1}", style = MaterialTheme.typography.labelLarge)
                                OutlinedTextField(
                                    value = box.text,
                                    onValueChange = { value ->
                                        val index = edited.indexOfFirst { it.id == box.id }
                                        if (index >= 0) edited[index] = edited[index].copy(text = value)
                                        exportedUri = null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 2,
                                    label = { Text("Text inside this shape") }
                                )
                            }
                        }
                    }
                }
            }
            exportedUri?.let { uri ->
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(intent) }
                        .onFailure { status = "No compatible DOCX app found. Install Microsoft Word or another editor to print." }
                }) { Text("Open in Word / Print") }
            }
        }
    }
}
