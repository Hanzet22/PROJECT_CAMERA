package net.sourceforge.opencamera.gcam

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * PROJECT_CAMERA Phase 4a: library of imported GCam community configs
 * (LMC 8.4 / AGC 8.4 style XML files).
 *
 * Files are copied into `filesDir/gcam/configs` (app-private, no storage
 * permission) and the active config is persisted in SharedPreferences,
 * mirroring the "load config" behavior of LMC 8.4 without its
 * device-root folder requirements.
 */
class GcamConfigStore(context: Context) {

    private val appContext: Context = context.applicationContext
    private val dir = File(appContext.filesDir, "gcam/configs").apply { mkdirs() }
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Copies the document at [uri] into the library, parses it and activates it. */
    fun importFrom(uri: Uri, suggestedName: String?): GcamConfig {
        val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("cannot open $uri")
        if (bytes.isEmpty()) throw IOException("empty config file")
        val file = uniqueFile(sanitize(suggestedName))
        file.writeBytes(bytes)
        val config = file.reader().use { GcamConfigParser.parse(file.nameWithoutExtension, it) }
        prefs.edit().putString(KEY_ACTIVE, config.displayName).apply()
        return config
    }

    fun list(): List<GcamConfig> =
        dir.listFiles { f -> f.isFile && f.extension.equals("xml", true) }
            ?.sortedBy { it.name }
            ?.map { file -> file.reader().use { GcamConfigParser.parse(file.nameWithoutExtension, it) } }
            ?: emptyList()

    fun activeName(): String? = prefs.getString(KEY_ACTIVE, null)

    fun setActive(displayName: String) {
        prefs.edit().putString(KEY_ACTIVE, displayName).apply()
    }

    fun clearActive() {
        prefs.edit().remove(KEY_ACTIVE).apply()
    }

    /** Loads and parses the active config, or null when none is stored. */
    fun active(): GcamConfig? {
        val name = activeName() ?: return null
        return list().firstOrNull { it.displayName == name }
    }

    /** The active profile, or [GcamProfile.DEFAULT] when nothing is loaded. */
    fun loadActiveProfile(): GcamProfile =
        active()?.let { GcamProfile.fromConfig(it) } ?: GcamProfile.DEFAULT

    /** Deletes every library file with [displayName]; clears the active pointer. */
    fun delete(displayName: String): Boolean {
        val targets = dir.listFiles { f -> f.isFile }
            ?.filter { it.nameWithoutExtension == displayName }
            ?: emptyList()
        targets.forEach { it.delete() }
        if (targets.isNotEmpty() && activeName() == displayName) clearActive()
        return targets.isNotEmpty()
    }

    private fun uniqueFile(name: String): File {
        var file = File(dir, name)
        if (file.exists()) {
            val base = file.nameWithoutExtension
            val ext = file.extension
            var n = 1
            while (file.exists()) {
                file = File(dir, "${base}_$n.$ext")
                n++
            }
        }
        return file
    }

    companion object {
        private const val PREFS = "pc_gcam"
        private const val KEY_ACTIVE = "active_config"

        private fun sanitize(name: String?): String {
            val cleaned = (name ?: "config.xml")
                .substringAfterLast('/')
                .replace(Regex("[^A-Za-z0-9._ -]"), "_")
                .trim()
            val withExt = if (cleaned.endsWith(".xml", true) && cleaned.length > 4) {
                cleaned
            } else {
                "$cleaned.xml"
            }
            return withExt.lowercase(Locale.US).take(96)
        }
    }
}
