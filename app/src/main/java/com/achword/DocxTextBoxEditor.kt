package com.achword

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

data class TextBoxEntry(
    val id: Int,
    val partName: String,
    val shapeIndex: Int,
    val originalText: String,
    val text: String
)

data class DocxEditSession(
    val originalBytes: ByteArray,
    val boxes: List<TextBoxEntry>
)

object DocxTextBoxEditor {
    private const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val TXBX = "txbxContent"

    private data class Part(val name: String, val bytes: ByteArray)

    fun open(bytes: ByteArray): DocxEditSession {
        val parts = unzip(bytes)
        val found = mutableListOf<TextBoxEntry>()
        var globalId = 0
        for (part in parts) {
            if (!part.name.endsWith(".xml", ignoreCase = true)) continue
            val doc = runCatching { parse(part.bytes) }.getOrNull() ?: continue
            val boxes = doc.getElementsByTagNameNS(W_NS, TXBX)
            for (i in 0 until boxes.length) {
                val box = boxes.item(i) as? Element ?: continue
                val text = paragraphTexts(box).joinToString("\n")
                found += TextBoxEntry(globalId++, part.name, i, text, text)
            }
        }
        return DocxEditSession(bytes, found)
    }

    fun write(session: DocxEditSession, edited: List<TextBoxEntry>): ByteArray {
        val replacements = edited.associateBy { it.partName to it.shapeIndex }
        val parts = unzip(session.originalBytes).map { part ->
            if (!part.name.endsWith(".xml", ignoreCase = true)) return@map part
            val doc = runCatching { parse(part.bytes) }.getOrNull() ?: return@map part
            val boxes = doc.getElementsByTagNameNS(W_NS, TXBX)
            var changed = false
            for (i in 0 until boxes.length) {
                val item = replacements[part.name to i] ?: continue
                val box = boxes.item(i) as? Element ?: continue
                if (item.text != item.originalText) {
                    replaceParagraphText(box, item.text)
                    changed = true
                }
            }
            if (changed) Part(part.name, serialize(doc)) else part
        }
        return zip(parts)
    }

    private fun paragraphTexts(box: Element): List<String> {
        val paragraphs = descendants(box, W_NS, "p")
        if (paragraphs.isEmpty()) return listOf(allTextNodes(box).joinToString("") { it.textContent ?: "" })
        return paragraphs.map { p -> allTextNodes(p).joinToString("") { it.textContent ?: "" } }
    }

    private fun replaceParagraphText(box: Element, replacement: String) {
        val paragraphs = descendants(box, W_NS, "p")
        val targets = if (paragraphs.isEmpty()) listOf(box) else paragraphs
        val lines = replacement.split('\n')
        targets.forEachIndexed { index, target ->
            val textNodes = allTextNodes(target)
            if (textNodes.isEmpty()) return@forEachIndexed
            val value = when {
                index < lines.size -> lines[index]
                index == targets.lastIndex && lines.size > targets.size ->
                    lines.drop(index).joinToString("\n")
                else -> ""
            }
            textNodes.forEachIndexed { textIndex, node ->
                node.textContent = if (textIndex == 0) value else ""
                if (node is Element) {
                    if (value.startsWith(" ") || value.endsWith(" ")) {
                        node.setAttributeNS("http://www.w3.org/XML/1998/namespace", "xml:space", "preserve")
                    }
                }
            }
        }
    }

    private fun allTextNodes(root: Node): List<Node> {
        val result = mutableListOf<Node>()
        fun walk(node: Node) {
            if (node.nodeType == Node.ELEMENT_NODE &&
                node.namespaceURI == W_NS && node.localName == "t") result += node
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

    private fun descendants(root: Element, ns: String, local: String): List<Element> {
        val nodes = root.getElementsByTagNameNS(ns, local)
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun parse(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    private fun serialize(doc: Document): ByteArray {
        val factory = TransformerFactory.newInstance().apply {
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "")
        }
        val transformer = factory.newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        }
        val output = ByteArrayOutputStream()
        transformer.transform(DOMSource(doc), StreamResult(output))
        return output.toByteArray()
    }

    private fun unzip(bytes: ByteArray): List<Part> {
        val result = mutableListOf<Part>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (!entry.isDirectory) result += Part(entry.name, input.readBytes())
                input.closeEntry()
            }
        }
        return result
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
