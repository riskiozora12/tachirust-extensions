package eu.kanade.tachiyomi.multisrc.hostlock

import org.json.JSONArray
import org.json.JSONObject

/**
 * Null-safe JSON text access, shared by every extension (28 Dec 2026).
 *
 * On older Android org.json (the owner's Android 11 included),
 * [JSONObject.optString] turns an explicit JSON null into the literal
 * text "null" instead of "". That silently emptied covers/readers and
 * dropped every CosmicScans chapter (redirect_link: null on 642/642
 * chapters). Nullable fields must go through this helper, never raw
 * optString -- tools/validate.py rejects raw optString outside this
 * file.
 *
 * Returns null when the key is missing, JSON-null, blank, or the
 * literal text "null" a broken upstream sometimes sends as a string.
 */
fun JSONObject.optText(key: String): String? =
    if (isNull(key)) {
        null
    } else {
        optString(key).trim().takeIf { it.isNotBlank() && it != "null" }
    }

/** Same guard for array elements (image URL lists send nulls too). */
fun JSONArray.optText(index: Int): String? =
    if (isNull(index)) {
        null
    } else {
        optString(index).trim().takeIf { it.isNotBlank() && it != "null" }
    }
