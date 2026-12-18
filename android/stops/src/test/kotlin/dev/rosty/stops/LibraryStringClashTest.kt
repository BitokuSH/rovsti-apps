package dev.rosty.stops

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * An app string named like a library string replaces it in the merged resources. `:platform`'s alarm notification once
 * read Stops' `alarm_snooze` ("Snooze %1$d min") and showed it unformatted on the heads-up and the lock-screen alarm. A
 * shared name is allowed only with the same text in every language.
 */
class LibraryStringClashTest {
    private val libraries = listOf("platform", "design", "shell", "wa", "map", "core-bridge")

    private fun strings(file: File): Map<String, String> {
        if (!file.isFile) return emptyMap()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.documentElement.childNodes
        return (0 until nodes.length)
            .map { nodes.item(it) }
            .filter { it.nodeName == "string" || it.nodeName == "plurals" }
            .associate { it.attributes.getNamedItem("name").nodeValue to it.textContent.trim() }
    }

    @Test fun noStopsStringReplacesALibraryStringWithOtherText() {
        val clashes = mutableListOf<String>()
        for (dir in listOf("values", "values-tr")) {
            val app = strings(File("src/main/res/$dir/strings.xml"))
            for (lib in libraries) {
                val theirs = strings(File("../$lib/src/main/res/$dir/strings.xml"))
                for ((name, text) in theirs) {
                    val ours = app[name] ?: continue
                    if (ours != text) clashes += "$dir/$name: :$lib \"$text\" vs :stops \"$ours\""
                }
            }
        }
        assertEquals(emptyList<String>(), clashes)
    }
}
