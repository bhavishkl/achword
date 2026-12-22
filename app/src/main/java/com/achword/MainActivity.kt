package com.achword

import android.content.Intent
import android.os.Bundle
import androidx.core.content.FileProvider
import java.io.File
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
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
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
    val oxygenSaturation: String = ""
) {
    fun value(field: PatientField): String = when (field) {
        PatientField.PATIENT_NAME -> patientName
        PatientField.AGE -> age
        PatientField.SEX -> sex
        PatientField.WEIGHT -> weight
        PatientField.BP -> bp
        PatientField.OXYGEN_SATURATION -> oxygenSaturation
    }

    fun withValue(field: PatientField, value: String): PatientForm = when (field) {
        PatientField.PATIENT_NAME -> copy(patientName = value)
        PatientField.AGE -> copy(age = value)
        PatientField.SEX -> copy(sex = value)
        PatientField.WEIGHT -> copy(weight = value)
        PatientField.BP -> copy(bp = value)
        PatientField.OXYGEN_SATURATION -> copy(oxygenSaturation = value)
    }

    companion object {
        fun from(fields: List<PatientFieldEntry>): PatientForm {
            var form = PatientForm()
            fields.forEach { entry ->
                val editableValue = when (entry.field) {
                    PatientField.WEIGHT -> entry.value.removeSuffix("Kg").removeSuffix("kg").trim()
                    PatientField.OXYGEN_SATURATION -> entry.value.removeSuffix("%").trim()
                    else -> entry.value
                }
                form = form.withValue(entry.field, editableValue)
            }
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
    var showEditor by remember { mutableStateOf(false) }

    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val parsed = DocxTextBoxEditor.open(bytes)
                session = parsed
                form = PatientForm.from(parsed.fields)
                fileName = uri.lastPathSegment ?: "Selected DOCX"
                showEditor = true
                status = "Template loaded successfully."
            }.onFailure {
                session = null
                showEditor = false
                status = "Could not load this patient template: ${it.message}"
            }
        }
    }

    fun printDocument() {
        runCatching {
            val current = session ?: error("Open a patient template first.")
            val updated = current.fields.map { entry ->
                val entered = form.value(entry.field).trim()
                val documentValue = when (entry.field) {
                    PatientField.WEIGHT -> if (entered.isBlank()) "" else "${entered}Kg"
                    PatientField.OXYGEN_SATURATION -> if (entered.isBlank()) "" else "${entered}%"
                    else -> entered
                }
                entry.copy(value = documentValue)
            }
            val output = DocxTextBoxEditor.write(current, updated)
            val outputFile = File(context.cacheDir, "patient-print-${System.currentTimeMillis()}.docx")
            outputFile.writeBytes(output)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outputFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Open patient document to print"))
            showEditor = false
            status = "Patient document opened. Choose Print in your DOCX app."
        }.onFailure { status = "Could not open document for printing: ${it.message}" }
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
                "Open the patient DOCX. Edit six patient fields in the modal; the date, notices, serial number and lung logo remain unchanged.",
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
            }

        }
    }

    if (showEditor && session != null) {
        PatientEditorDialog(
            form = form,
            onValueChange = { field, value -> form = form.withValue(field, value) },
            onDismiss = { showEditor = false },
            onPrint = { printDocument() }
        )
    }
}

@Composable
private fun PatientEditorDialog(
    form: PatientForm,
    onValueChange: (PatientField, String) -> Unit,
    onDismiss: () -> Unit,
    onPrint: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val focusRequesters = remember { List(PatientField.values().size) { FocusRequester() } }

    LaunchedEffect(Unit) {
        focusRequesters.firstOrNull()?.requestFocus()
    }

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
                    val isLast = index == PatientField.values().lastIndex
                    val keyboardType = when (field) {
                        PatientField.AGE, PatientField.WEIGHT, PatientField.OXYGEN_SATURATION -> KeyboardType.Number
                        else -> KeyboardType.Text
                    }
                    OutlinedTextField(
                        value = form.value(field),
                        onValueChange = { raw ->
                            val value = if (field == PatientField.PATIENT_NAME || field == PatientField.SEX) {
                                capitalizeWords(raw)
                            } else raw
                            onValueChange(field, value)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequesters[index]),
                        singleLine = true,
                        label = {
                            Text(
                                when (field) {
                                    PatientField.WEIGHT -> "${index + 1}. Weight"
                                    PatientField.OXYGEN_SATURATION -> "${index + 1}. Saturation"
                                    else -> "${index + 1}. ${field.label}"
                                }
                            )
                        },
                        suffix = {
                            when (field) {
                                PatientField.WEIGHT -> Text("Kg")
                                PatientField.OXYGEN_SATURATION -> Text("%")
                                else -> Unit
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            keyboardType = keyboardType,
                            imeAction = if (isLast) ImeAction.Done else ImeAction.Next
                        ),
                        keyboardActions = KeyboardActions(
                            onNext = {
                                focusRequesters.getOrNull(index + 1)?.requestFocus()
                            },
                            onDone = { focusManager.clearFocus() }
                        )
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                PatientPreview(form)
            }
        },
        confirmButton = {
            Button(onClick = {
                focusManager.clearFocus()
                onPrint()
            }) { Text("Print") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun capitalizeWords(value: String): String =
    value.split(" ").joinToString(" ") { word ->
        if (word.isEmpty()) word else word.replaceFirstChar { character ->
            if (character.isLowerCase()) character.titlecase() else character.toString()
        }
    }

@Composable
private fun PatientPreview(form: PatientForm) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Preview", style = MaterialTheme.typography.titleMedium)
            PreviewRow("Patient name", form.patientName)
            PreviewRow("Age", form.age)
            PreviewRow("Sex", form.sex)
            PreviewRow("Weight", form.weight, "Kg")
            PreviewRow("BP", form.bp)
            PreviewRow("Saturation", form.oxygenSaturation, "%")
        }
    }
}

@Composable
private fun PreviewRow(label: String, value: String, suffix: String = "") {
    val displayValue = if (value.isBlank()) "—" else value.trim() + suffix
    Text("$label: $displayValue", style = MaterialTheme.typography.bodyMedium)
}
