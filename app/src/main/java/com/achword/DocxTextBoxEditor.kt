package com.achword

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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
    OXYGEN_SATURATION("Oxygen saturation", "1167955061"),
    SERIAL_NUMBER("Serial number", "1639404549")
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
            val document = parse(part.bytes)
            val anchors = document.getElementsByTagNameNS(WP_NS, "anchor")
            var changed = false

            for (index in 0 until anchors.length) {
                val anchor = anchors.item(index) as? Element ?: continue
                val docPr = anchor.getElementsByTagNameNS(WP_NS, "docPr").item(0) as? Element ?: continue
                val shapeId = docPr.getAttribute("id")
                val replacement = values[shapeId] ?: continue
                val original = session.fields.firstOrNull { it.field.shapeId == shapeId }?.originalText
                    ?: continue
                if (replacement == original) continue
                val paragraph = firstTextBoxParagraph(anchor)
                    ?: error("Patient field shape $shapeId has no text paragraph.")
                replaceFirstParagraphText(paragraph, replacement)
                changed = true
            }
            if (changed) Part(part.name, serialize(document)) else part
        }
        return zip(parts)
    }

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
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun serialize(document: Document): ByteArray {
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        }
        val output = ByteArrayOutputStream()
        transformer.transform(DOMSource(document), StreamResult(output))
        return output.toByteArray()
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
