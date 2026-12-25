package net.sourceforge.opencamera.gcam

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.Reader
import java.util.Locale

/** Which GCam port family an imported config belongs to. */
enum class GcamFamily(val displayName: String) {
    LMC_8_4("LMC 8.4 (Hasli)"),
    AGC_8_4("AGC 8.4"),
    GENERIC_GCAM("Generic GCam-style")
}

/**
 * One imported config file in the GCam community format used by LMC 8.4
 * and AGC 8.4 (an XML document whose settings are key/value pairs, usually
 * `<storage><setting key="..." value="..."/></storage>`).
 */
data class GcamConfig(
    val displayName: String,
    val family: GcamFamily,
    val settings: Map<String, String>,
    val warnings: List<String>
)

/**
 * PROJECT_CAMERA Phase 4a: tolerant parser for the GCam community config
 * format (LMC 8.4 / AGC 8.4 style XML).
 *
 * Community configs vary a lot between devices and mod releases, so the
 * parser is deliberately forgiving:
 * - any tag that carries BOTH a key/name attribute and a value attribute
 *   counts as a setting (`setting`, `entry`, `param`, ...);
 * - `string`/`bool`/`int`/`float` value tags (`<string name="k">v</string>`)
 *   are supported through their text content;
 * - nested `storage`/`map`/`settings` groups are flattened;
 * - malformed XML yields a config with an empty settings map and a
 *   warning instead of throwing.
 *
 * The mod family (LMC 8.4 vs AGC 8.4) is detected from the file name and
 * the settings keys.
 */
object GcamConfigParser {

    private const val MAX_SETTINGS = 4096

    /** Parses [source] into a [GcamConfig]; never throws. */
    fun parse(displayName: String, source: Reader): GcamConfig {
        val settings = LinkedHashMap<String, String>()
        val warnings = mutableListOf<String>()
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(source)
            var pendingKey: String? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.lowercase(Locale.US).substringAfter(':')
                        val key = attr(parser, "key") ?: attr(parser, "name")
                        val value = attr(parser, "value")
                        if (key != null && value != null) {
                            addSetting(settings, warnings, key, value)
                            pendingKey = null
                        } else if (key != null && isTextValueTag(tag)) {
                            pendingKey = key
                        } else {
                            pendingKey = null
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val key = pendingKey
                        val text = parser.text?.trim()
                        if (key != null && !text.isNullOrEmpty()) {
                            addSetting(settings, warnings, key, text)
                            pendingKey = null
                        }
                    }
                    XmlPullParser.END_TAG -> pendingKey = null
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            warnings.add("parser: ${e.message ?: e.javaClass.simpleName}")
        }
        return GcamConfig(
            displayName = displayName,
            family = detectFamily(displayName, settings.keys),
            settings = settings,
            warnings = warnings
        )
    }

    private fun addSetting(
        settings: MutableMap<String, String>,
        warnings: MutableList<String>,
        key: String,
        value: String
    ) {
        if (settings.size >= MAX_SETTINGS) {
            if (warnings.size < 8) warnings.add("truncated at $MAX_SETTINGS settings")
            return
        }
        settings[key] = value
    }

    private fun isTextValueTag(tag: String): Boolean =
        tag == "string" || tag == "bool" || tag == "int" || tag == "float" ||
            tag == "setting" || tag == "entry"

    private fun attr(parser: XmlPullParser, name: String): String? {
        for (i in 0 until parser.attributeCount) {
            val attrName = parser.getAttributeName(i).lowercase(Locale.US).substringAfter(':')
            if (attrName == name) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }

    private fun detectFamily(displayName: String, keys: Set<String>): GcamFamily {
        val name = displayName.uppercase(Locale.US)
        val joined = keys.take(512).joinToString(" ").lowercase(Locale.US)
        return when {
            name.contains("LMC") || joined.contains("lmc") || joined.contains("libpatcher") ->
                GcamFamily.LMC_8_4
            name.contains("AGC") || joined.contains("agc_") || joined.contains("agcpower") ->
                GcamFamily.AGC_8_4
            else -> GcamFamily.GENERIC_GCAM
        }
    }
}
