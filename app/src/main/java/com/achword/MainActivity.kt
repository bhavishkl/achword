package com.achword

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AchWordScreen() }
    }
}

private data class PatientForm(
    val patientName: String = "",
    val age: String = "",
    val sex: String = "",
    val weight: String = "",
    val bp: String = "",
    val oxygenSaturation: String = "",
    val serialNumber: String = ""
) {
    fun value(field: PatientField): String = when (field) {
        PatientField.PATIENT_NAME -> patientName
        PatientField.AGE -> age
        PatientField.SEX -> sex
        PatientField.WEIGHT -> weight
        PatientField.BP -> bp
        PatientField.OXYGEN_SATURATION -> oxygenSaturation
        PatientField.SERIAL_NUMBER -> serialNumber
    }

    fun withValue(field: PatientField, value: String): PatientForm = when (field) {
        PatientField.PATIENT_NAME -> copy(patientName = value)
        PatientField.AGE -> copy(age = value)
        PatientField.SEX -> copy(sex = value)
        PatientField.WEIGHT -> copy(weight = value)
        PatientField.BP -> copy(bp = value)
        PatientField.OXYGEN_SATURATION -> copy(oxygenSaturation = value)
        PatientField.SERIAL_NUMBER -> copy(serialNumber = value)
    }

    companion object {
        fun from(fields: List<PatientFieldEntry>): PatientForm {
            var form = PatientForm()
            fields.forEach { form = form.withValue(it.field, it.value) }
            return form
        }
    }
}

@Composable
private fun AchWordScreen() {
    val context = LocalContext.current
    var session by remember { mutableStateOf<DocxEditSession?>(null) }
    var form by remember { mutableStateOf(PatientForm()) }
    var fileName by remember { mutableStateOf("No document selected") }
    var status by remember { mutableStateOf("Open your patient DOCX template to begin.") }
    var exportedUri by remember { mutableStateOf<Uri?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val parsed = DocxTextBoxEditor.open(bytes)
                session = parsed
                form = PatientForm.from(parsed.fields)
                fileName = uri.lastPathSegment ?: "Selected DOCX"
                exportedUri = null
                showEditor = true
                status = "Template loaded successfully."
            }.onFailure {
                session = null
                showEditor = false
                status = "Could not load this patient template: ${it.message}"
            }
        }
    }

    val saveDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
    ) { uri ->
        if (uri != null) {
            runCatching {
                val current = session ?: error("Open a patient template first.")
                val updated = current.fields.map { entry ->
                    entry.copy(value = form.value(entry.field))
                }
                val output = DocxTextBoxEditor.write(current, updated)
                context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(output) }
                exportedUri = uri
                showEditor = false
                status = "Saved. Patient fields updated; the date, red notices and lung image were left unchanged."
            }.onFailure {
                status = "Save failed: ${it.message}"
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("AchWord", style = MaterialTheme.typography.headlineLarge)
            Text("Patient template editor", style = MaterialTheme.typography.titleMedium)
            Text(
                "Open the patient DOCX. Edit the seven patient fields in the modal; the date, notices and lung logo are not editable.",
                style = MaterialTheme.typography.bodyMedium
            )
            Button(onClick = {
                openDocument.launch(
                    arrayOf(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "application/zip"
                    )
                )
            }) {
                Text("Open DOCX template")
            }
            Text(fileName, style = MaterialTheme.typography.labelLarge)
            Text(status, style = MaterialTheme.typography.bodySmall)

            if (session != null) {
                Button(onClick = { showEditor = true }) {
                    Text("Edit patient details")
                }
                Button(onClick = {
                    saveDocument.launch("patient-${System.currentTimeMillis()}.docx")
                }) {
                    Text("Save patient DOCX")
                }
            }

            exportedUri?.let { uri ->
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(
                            uri,
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        )
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(intent) }
                        .onFailure { status = "No compatible DOCX app found. Open the saved file in Word to print." }
                }) {
                    Text("Open saved DOCX")
                }
            }
        }
    }

    if (showEditor && session != null) {
        PatientEditorDialog(
            form = form,
            onValueChange = { field, value -> form = form.withValue(field, value) },
            onDismiss = { showEditor = false },
            onSave = {
                saveDocument.launch("patient-${System.currentTimeMillis()}.docx")
            }
        )
    }
}

@Composable
private fun PatientEditorDialog(
    form: PatientForm,
    onValueChange: (PatientField, String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Patient details") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                PatientField.values().forEachIndexed { index, field ->
                    OutlinedTextField(
                        value = form.value(field),
                        onValueChange = { onValueChange(field, it) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("${index + 1}. ${field.label}") }
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onSave) { Text("Save DOCX") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
