package dev.remotepad.layout

import kotlinx.serialization.json.Json
import java.io.File

object LayoutJson {
    private val json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "kind"
    }

    fun encodeList(layouts: List<Layout>): String = json.encodeToString(layouts)
    fun decodeList(text: String): List<Layout> = json.decodeFromString(text)
    fun encode(layout: Layout): String = json.encodeToString(layout)

    /**
     * Parses a layout someone shared. It gets fresh ids so it can't collide
     * with a layout that's already here.
     */
    fun decodeShared(text: String): Layout {
        val l: Layout = json.decodeFromString(text.trim())
        return l.copy(id = newId(), controls = l.controls.map { it.copy(id = newId()) })
    }
}

/** Saves layouts as JSON in the app's private storage. */
class LayoutStore(private val file: File) {
    fun load(): List<Layout> {
        if (!file.exists()) return Templates.defaults()
        return try {
            LayoutJson.decodeList(file.readText())
        } catch (e: Exception) {
            // Keep the unreadable file for inspection rather than overwriting it.
            file.renameTo(File(file.path + ".bad"))
            Templates.defaults()
        }
    }

    fun save(layouts: List<Layout>) {
        // Write then rename, so a crash mid-write can't leave half a file.
        val tmp = File(file.path + ".tmp")
        tmp.writeText(LayoutJson.encodeList(layouts))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
