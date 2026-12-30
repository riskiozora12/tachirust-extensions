package eu.kanade.tachiyomi.multisrc.mangago

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import app.cash.quickjs.QuickJs
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Diadaptasi dari parser Mangago Keiyoushi
 * (keiyoushi/extensions-source, Apache-2.0, commit 1dea1cc,
 * Descrambler.kt). SoJsonV4Deobfuscator port MIT
 * hax0r31337/JSDec, atribusi di bawah dipertahankan.
 */
object Descrambler {
    fun decodeImageList(
        encryptedImages: ByteArray,
        chapterJs: String,
    ): List<String> {
        val key = findHex(chapterJs, "key").decodeHex()
        val iv = findHex(chapterJs, "iv").decodeHex()
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            IvParameterSpec(iv),
        )
        var imageList = cipher.doFinal(encryptedImages)
            .decodeToString().trimEnd('\u0000')
        imageList = unscrambleImageList(imageList, chapterJs)
        val cols = COLS_REGEX.find(chapterJs)?.groupValues?.get(1)
            .orEmpty()
        val imageKeyScript = chapterJs
            .substringAfter("var renImg = function(img,width,height,id){")
            .substringBefore("key = key.split(")
            .lineSequence()
            .filter { line -> JS_FILTERS.none(line::contains) }
            .joinToString("\n")
            .replace("img.src", "url")
        return QuickJs.create().use { quickJs ->
            quickJs.execute(REPLACE_POS_BYTECODE)
            quickJs.evaluate(
                "function getDescramblingKey(url) { " +
                    "$imageKeyScript; return key; }",
            )
            imageList.split(",").map { imageUrl ->
                if (imageUrl.contains("cspiclink")) {
                    val descKey = quickJs.evaluate(
                        """getDescramblingKey("$imageUrl");""",
                    ) as String
                    "$imageUrl#desckey=$descKey&cols=$cols"
                } else {
                    imageUrl
                }
            }
        }
    }

    fun unscrambleImage(
        image: InputStream,
        key: String,
        cols: Int,
    ): ResponseBody {
        val bitmap = BitmapFactory.decodeStream(image)
        val result = Bitmap.createBitmap(
            bitmap.width,
            bitmap.height,
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(result)
        val unitWidth = bitmap.width / cols
        val unitHeight = bitmap.height / cols
        val keyArray = key.split("a")
        for (index in 0 until cols * cols) {
            val keyValue = keyArray[index].ifEmpty { "0" }.toInt()
            val destinationRow = keyValue.floorDiv(cols)
            val sourceRow = index.floorDiv(cols)
            val sourceX = (index - sourceRow * cols) * unitWidth
            val sourceY = sourceRow * unitHeight
            val destinationX =
                (keyValue - destinationRow * cols) * unitWidth
            val destinationY = destinationRow * unitHeight
            canvas.drawBitmap(
                bitmap,
                Rect(
                    sourceX,
                    sourceY,
                    sourceX + unitWidth,
                    sourceY + unitHeight,
                ),
                Rect(
                    destinationX,
                    destinationY,
                    destinationX + unitWidth,
                    destinationY + unitHeight,
                ),
                null,
            )
        }
        val buffer = okio.Buffer()
        result.compress(Bitmap.CompressFormat.JPEG, 90, buffer.outputStream())
        bitmap.recycle()
        result.recycle()
        return buffer.asResponseBody("image/jpeg".toMediaTypeOrNull())
    }

    private fun findHex(input: String, variable: String): String =
        HEX_REGEX.findAll(input)
            .firstOrNull { it.groupValues[1] == variable }
            ?.groupValues?.get(2).orEmpty()

    private fun String.decodeHex(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun String.unscramble(keys: List<Int>): String {
        var result = this
        keys.reversed().forEach { key ->
            for (index in result.length - 1 downTo key) {
                if (index % 2 != 0) {
                    val previous = result[index - key]
                    result = result.replaceRange(
                        index - key..index - key,
                        result[index].toString(),
                    )
                    result = result.replaceRange(
                        index..index,
                        previous.toString(),
                    )
                }
            }
        }
        return result
    }

    private fun unscrambleImageList(
        imageList: String,
        js: String,
    ): String {
        val keyLocations = KEY_LOCATION_REGEX.findAll(js)
            .map { it.groupValues[1].toInt() }
            .distinct().toList()
        val keys = keyLocations.map {
            imageList[it].digitToIntOrNull() ?: return imageList
        }
        var result = imageList
        keyLocations.forEachIndexed { index, location ->
            result = result.removeRange(
                location - index..location - index,
            )
        }
        return result.unscramble(keys)
    }

    private val KEY_LOCATION_REGEX =
        Regex("""str\.charAt\(\s*(\d+)\s*\)""")
    private val COLS_REGEX =
        Regex("""var\s*widthnum\s*=\s*heightnum\s*=\s*(\d+);""")
    private val HEX_REGEX = Regex(
        """var\s+(key|iv)\s*=\s*CryptoJS\.enc\.Hex\.parse\("([0-9a-zA-Z]+)"\)""",
    )
    private val JS_FILTERS = listOf(
        "jQuery", "document", "getContext", "toDataURL",
        "getImageData", "width", "height",
    )
    private val REPLACE_POS_BYTECODE by lazy {
        QuickJs.create().use {
            it.compile(
                """
                function replacePos(strObj, pos, replacetext) {
                    var str = strObj.substr(0, pos) + replacetext +
                        strObj.substring(pos + 1, strObj.length);
                    return str;
                }
                """.trimIndent(),
                "?",
            )
        }
    }
}

/*
    Ported from https://github.com/hax0r31337/JSDec/blob/master/js/dec.js
    SPDX-License-Identifier: MIT
    Copyright (c) 2020 liulihaocai
 */
object SoJsonV4Deobfuscator {
    private val splitRegex: Regex = Regex("""[a-zA-Z]+""")

    fun decode(jsf: String): String {
        if (!jsf.startsWith("['sojson.v4']")) {
            throw IllegalArgumentException(
                "Obfuscated code is not sojson.v4",
            )
        }
        val args = jsf.substring(240, jsf.length - 59)
            .split(splitRegex)
        return args.map { it.toInt().toChar() }.joinToString("")
    }
}
