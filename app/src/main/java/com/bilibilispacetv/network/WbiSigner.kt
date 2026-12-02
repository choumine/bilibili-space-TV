package com.bilibilispacetv.network

import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Implements Bilibili's WBI parameter signing mechanism (mixin key permutation + MD5 w_rid).
 */
object WbiSigner {

    private val mixinKeyEncTab = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52
    )

    private val invalidValueCharsRegex = Regex("[!'()*]")

    fun extractKeyFromUrl(url: String): String {
        val fileName = url.substringAfterLast('/')
        return fileName.substringBefore('.')
    }

    fun deriveMixinKey(imgKey: String, subKey: String): String {
        val combined = imgKey + subKey
        if (combined.length < 64) {
            return combined.take(32)
        }
        val sb = StringBuilder(32)
        for (i in 0 until 32) {
            sb.append(combined[mixinKeyEncTab[i]])
        }
        return sb.toString()
    }

    fun sign(
        params: Map<String, String>,
        mixinKey: String,
        timestampSeconds: Long = System.currentTimeMillis() / 1000L
    ): String {
        val sorted = sortedMapOf<String, String>()
        for ((k, v) in params) {
            sorted[k] = v.replace(invalidValueCharsRegex, "")
        }
        sorted["wts"] = timestampSeconds.toString()

        val query = sorted.entries.joinToString("&") { (k, v) ->
            "${encodeRfc3986(k)}=${encodeRfc3986(v)}"
        }
        val md5Hex = md5(query + mixinKey)
        return "$query&w_rid=$md5Hex"
    }

    fun encodeRfc3986(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")
    }

    private fun md5(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (byte in digest) {
            sb.append(String.format("%02x", byte))
        }
        return sb.toString()
    }
}
