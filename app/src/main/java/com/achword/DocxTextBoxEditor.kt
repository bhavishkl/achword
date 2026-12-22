package com.achword

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

enum class PatientField(val label: String, val shapeId: String) {
    PATIENT_NAME("Patient name", "527205312"),
    AGE("Age", "115725352"),
    SEX("Sex", "362061834"),
    WEIGHT("Weight", "1816268612"),
    BP("BP", "1084383589"),
    OXYGEN_SATURATION("Saturation", "1167955061")
}

data class PatientFieldEntry(val field: PatientField, val originalText: String, val value: String)
data class DocxEditSession(val originalBytes: ByteArray, val fields: List<PatientFieldEntry>)

object DocxTextBoxEditor {
    private const val DOCUMENT_XML = "word/document.xml"
    private const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val WP_NS = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val WPS_NS = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"
    private data class Part(val name: String, val bytes: ByteArray)

    fun open(bytes: ByteArray): DocxEditSession {
        val documentPart = unzip(bytes).firstOrNull { it.name == DOCUMENT_XML }
            ?: error("This DOCX is missing word/document.xml.")
        val document = parse(documentPart.bytes)
        val anchors = document.getElementsByTagNameNS(WP_NS, "anchor")
        val valuesById = mutableMapOf<String, String>()

        for (index in 0 until anchors.length) {
            val anchor = anchors.item(index) as? Element ?: continue
            val docPr = anchor.getElementsByTagNameNS(WP_NS, "docPr").item(0) as? Element ?: continue
            val shapeId = docPr.getAttribute("id")
            if (PatientField.values().none { it.shapeId == shapeId }) continue
            val paragraph = firstTextBoxParagraph(anchor) ?: continue
            valuesById[shapeId] = paragraphText(paragraph).trim()
        }

        val missing = PatientField.values().filterNot { valuesById.containsKey(it.shapeId) }
        require(missing.isEmpty()) {
            "This document does not match the supported patient template. Missing: " +
                missing.joinToString { it.label }
        }

        val fields = PatientField.values().map { field ->
            val value = valuesById.getValue(field.shapeId)
            PatientFieldEntry(field, value, value)
        }
        return DocxEditSession(bytes, fields)
    }

    fun write(session: DocxEditSession, editedFields: List<PatientFieldEntry>): ByteArray {
        val values = editedFields.associate { it.field.shapeId to it.value }
        val parts = unzip(session.originalBytes).map { part ->
            if (part.name != DOCUMENT_XML) return@map part

            // Edit the original XML as text instead of parsing and serializing the whole
            // document. A DOM serializer can rewrite namespace declarations and other
            // Word-specific markup, which may change drawing layout and formatting.
            val originalXml = part.bytes.toString(Charsets.UTF_8)
            val anchorRegex = Regex("""<([A-Za-z_][\w.-]*):anchor\b[^>]*>[\s\S]*?</\1:anchor>""")
            val updatedXml = anchorRegex.replace(originalXml) { anchorMatch ->
                val anchorXml = anchorMatch.value
                val idMatch = Regex("""<[A-Za-z_][\w.-]*:docPr\b[^>]*\bid=["']([^"']+)["']""")
                    .find(anchorXml)
                val shapeId = idMatch?.groupValues?.getOrNull(1) ?: return@replace anchorXml
                val replacementText = values[shapeId] ?: return@replace anchorXml
                val originalText = session.fields.firstOrNull { it.field.shapeId == shapeId }?.originalText
                    ?: return@replace anchorXml
                if (replacementText == originalText) return@replace anchorXml

                val textBoxRegex = Regex("""<([A-Za-z_][\w.-]*):txbxContent\b[^>]*>[\s\S]*?</\1:txbxContent>""")
                val textBoxMatch = textBoxRegex.find(anchorXml)
                    ?: error("Patient field shape $shapeId has no text box.")
                val content = textBoxMatch.value.substringAfter('>').substringBeforeLast("</")
                val paragraphRegex = Regex("""<([A-Za-z_][\w.-]*):p\b[^>]*>[\s\S]*?</\1:p>""")
                val paragraphMatch = paragraphRegex.find(content)
                    ?: error("Patient field shape $shapeId has no text paragraph.")
                val updatedParagraph = replaceParagraphTextPreservingMarkup(
                    paragraphMatch.value,
                    replacementText
                )
                val updatedContent = content.replaceRange(paragraphMatch.range, updatedParagraph)
                val updatedTextBox = textBoxMatch.value.replace(content, updatedContent)
                anchorXml.replaceRange(textBoxMatch.range, updatedTextBox)
            }
            if (updatedXml == originalXml) part
            else Part(part.name, updatedXml.toByteArray(Charsets.UTF_8))
        }
        return zip(parts)
    }

    private fun replaceParagraphTextPreservingMarkup(paragraphXml: String, replacement: String): String {
        val textNodeRegex = Regex("""(<([A-Za-z_][\w.-]*):t\b[^>]*>)([\s\S]*?)(</\2:t>)""")
        var foundTextNode = false
        val updated = textNodeRegex.replace(paragraphXml) { match ->
            if (!foundTextNode) {
                foundTextNode = true
                match.groupValues[1] + escapeXmlText(replacement) + match.groupValues[4]
            } else {
                match.groupValues[1] + match.groupValues[4]
            }
        }
        require(foundTextNode) { "A patient field has no editable Word text run." }
        return updated
    }

    private fun escapeXmlText(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun firstTextBoxParagraph(anchor: Element): Element? {
        val textBox = anchor.getElementsByTagNameNS(WPS_NS, "txbx").item(0) as? Element ?: return null
        val content = textBox.getElementsByTagNameNS(W_NS, "txbxContent").item(0) as? Element ?: return null
        return content.getElementsByTagNameNS(W_NS, "p").item(0) as? Element
    }

    private fun paragraphText(paragraph: Element): String =
        textNodes(paragraph).joinToString("") { it.textContent ?: "" }

    private fun replaceFirstParagraphText(paragraph: Element, replacement: String) {
        val nodes = textNodes(paragraph)
        require(nodes.isNotEmpty()) { "A patient field has no editable Word text run." }
        nodes.forEachIndexed { index, node ->
            node.textContent = if (index == 0) replacement else ""
            if (index == 0 && (replacement.startsWith(" ") || replacement.endsWith(" "))) {
                (node as? Element)?.setAttributeNS(XML_NS, "xml:space", "preserve")
            }
        }
    }

    private fun textNodes(root: Node): List<Node> {
        val result = mutableListOf<Node>()
        fun walk(node: Node) {
            if (node.nodeType == Node.ELEMENT_NODE && node.namespaceURI == W_NS && node.localName == "t") {
                result += node
            }
            var child = node.firstChild
            while (child != null) {
                val next = child.nextSibling
                walk(child)
                child = next
            }
        }
        walk(root)
        return result
    }

    private fun parse(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { isXIncludeAware = false }
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        return builder.parse(ByteArrayInputStream(bytes))
    }

    private fun unzip(bytes: ByteArray): List<Part> {
        val parts = mutableListOf<Part>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (!entry.isDirectory) parts += Part(entry.name, input.readBytes())
                input.closeEntry()
            }
        }
        return parts
    }

    private fun zip(parts: List<Part>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            parts.forEach { part ->
                zip.putNextEntry(ZipEntry(part.name))
                zip.write(part.bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
