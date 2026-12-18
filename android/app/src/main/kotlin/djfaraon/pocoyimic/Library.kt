package djfaraon.pocoyimic

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Sound(
    val id: String,
    val name: String,
    val pcmFile: File,
    val durationMs: Long
)

object Library {

    private fun dir(context: Context): File =
        File(context.filesDir, "sounds").apply { mkdirs() }

    private fun indexFile(context: Context): File = File(dir(context), "index.json")

    fun list(context: Context): List<Sound> {
        val file = indexFile(context)
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONArray(file.readText())
            val sounds = mutableListOf<Sound>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val pcm = File(dir(context), obj.getString("file"))
                if (pcm.exists()) {
                    sounds.add(
                        Sound(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            pcmFile = pcm,
                            durationMs = obj.optLong("durationMs", 0)
                        )
                    )
                }
            }
            sounds
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, sounds: List<Sound>) {
        val array = JSONArray()
        for (sound in sounds) {
            array.put(
                JSONObject()
                    .put("id", sound.id)
                    .put("name", sound.name)
                    .put("file", sound.pcmFile.name)
                    .put("durationMs", sound.durationMs)
            )
        }
        indexFile(context).writeText(array.toString())
    }

    /** Imports and decodes one file. Blocking; call off the main thread. */
    fun import(context: Context, uri: Uri): Sound {
        val displayName = queryName(context, uri) ?: "Sonido"
        val cleanName = displayName.substringBeforeLast('.').ifBlank { "Sonido" }
        val id = UUID.randomUUID().toString()
        val pcmFile = File(dir(context), "$id.pcm")
        try {
            val durationMs = AudioDecoder.decodeToPcm(context, uri, pcmFile)
            val sound = Sound(id, cleanName, pcmFile, durationMs)
            save(context, list(context) + sound)
            return sound
        } catch (e: Exception) {
            pcmFile.delete()
            throw e
        }
    }

    fun delete(context: Context, sound: Sound) {
        sound.pcmFile.delete()
        save(context, list(context).filter { it.id != sound.id })
    }

    private fun queryName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) return cursor.getString(index)
        }
        return uri.lastPathSegment
    }
}
