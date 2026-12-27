package net.sourceforge.opencamera.pipeline.profile

import kotlinx.serialization.json.Json
import java.io.File

/**
 * Phase 6 (roadmap Tahap 2): file-backed store for `.pcprofile` documents.
 *
 * Layout: `<root>/profiles/<profile_id>.pcprofile` - one self-contained JSON
 * document per profile (roadmap §35). The store:
 *  - decodes tolerantly (unknown keys ignored, defaults filled),
 *  - migrates older schema versions on load (v1 -> v2 adds the description,
 *    timestamps and the noise stage; all defaulted, so migration is a
 *    version bump),
 *  - refuses documents from a future schema with a readable exception,
 *  - keeps every profile in its own file so hand edits stay possible.
 *
 * Pure JVM on purpose: the constructor takes the root directory, so
 * ProcessingProfileTest exercises the store without an Android device; the
 * studio activity wires it to `context.filesDir`.
 */
class ProfileStore(private val rootDir: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** Directory that holds the .pcprofile documents (created on demand). */
    fun dir(): File = File(rootDir, DIR_NAME).apply { mkdirs() }

    /** All stored profiles sorted by name; unreadable files are skipped. */
    fun list(): List<ProcessingProfile> =
        profileFiles()
            .mapNotNull { file -> runCatching { decode(file) }.getOrNull() }
            .sortedBy { it.name.lowercase() }

    /** Loads one profile by id (also the file stem); null when unknown. */
    fun load(id: String): ProcessingProfile? {
        val file = File(dir(), "$id.pcprofile")
        if (!file.isFile) return null
        return runCatching { decode(file) }.getOrNull()
    }

    /** Saves a profile (create or overwrite) and returns the file. */
    fun save(profile: ProcessingProfile): File {
        require(profile.id.matches(Regex(ProcessingProfile.ID_REGEX))) {
            "invalid profile id '${profile.id}'"
        }
        val file = File(dir(), "${profile.id}.pcprofile")
        file.writeText(json.encodeToString(ProcessingProfile.serializer(), profile))
        return file
    }

    /**
     * Imports a JSON document (v1 or v2 text, e.g. from the export button or
     * another device) and stores it under its own id.
     */
    fun import(text: String): ProcessingProfile {
        val parsed = json.decodeFromString(ProcessingProfile.serializer(), text)
        val migrated = migrate(parsed)
        save(migrated)
        return migrated
    }

    /** Raw JSON export (the stored pretty-printed document itself). */
    fun exportJson(id: String): String? {
        val file = File(dir(), "$id.pcprofile")
        return if (file.isFile) file.readText() else null
    }

    /** Deletes a profile; true when a file was actually removed. */
    fun delete(id: String): Boolean = File(dir(), "$id.pcprofile").delete()

    /**
     * Schema migration (roadmap §35: "Schema harus divalidasi, diberi
     * versi"): versions below current migrate forward, versions above
     * current are rejected.
     */
    fun migrate(profile: ProcessingProfile): ProcessingProfile = when {
        profile.schemaVersion == ProcessingProfile.SCHEMA_VERSION -> profile
        profile.schemaVersion < ProcessingProfile.SCHEMA_VERSION ->
            // v1 -> v2: description/createdAtMs/updatedAtMs/noise take defaults.
            profile.copy(schemaVersion = ProcessingProfile.SCHEMA_VERSION)
        else -> throw UnsupportedSchemaException(
            found = profile.schemaVersion,
            supported = ProcessingProfile.SCHEMA_VERSION,
        )
    }

    /** Seeds the built-in defaults into an empty store. */
    fun seedDefaults() {
        if (list().isNotEmpty()) return
        val now = System.currentTimeMillis()
        save(DefaultProfiles.neutral(now))
        save(DefaultProfiles.punch(now))
    }

    private fun profileFiles(): List<File> =
        dir().listFiles { f -> f.isFile && f.name.endsWith(FILE_SUFFIX) }?.toList() ?: emptyList()

    private fun decode(file: File): ProcessingProfile =
        migrate(json.decodeFromString(ProcessingProfile.serializer(), file.readText()))

    /** Thrown when a document was written by a newer schema than supported. */
    class UnsupportedSchemaException(val found: Int, val supported: Int) :
        IllegalStateException(
            "profile schema v$found is newer than the supported v$supported - update the app"
        )

    companion object {
        const val DIR_NAME = "profiles"
        const val FILE_SUFFIX = ".pcprofile"
    }
}
