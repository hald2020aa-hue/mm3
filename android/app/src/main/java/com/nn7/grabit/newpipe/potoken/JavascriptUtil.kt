package com.nn7.grabit.newpipe.potoken

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * Small JSON/base64 adapter for NewPipe's Web PO Token flow.
 * Derived from YTDLnis (GPL-3.0); see THIRD_PARTY_NOTICES.md.
 */
object JavascriptUtil {
    fun parseChallengeData(rawChallengeData: String): String {
        val scrambled = JSONArray(rawChallengeData)
        val second = scrambled.opt(1)
        val challengeData = if (second is String) {
            JSONArray(descramble(second))
        } else {
            scrambled.getJSONArray(1)
        }

        val safeScript = firstString(challengeData.optJSONArray(1))
        val trustedUrl = firstString(challengeData.optJSONArray(2))
        return JSONObject()
            .put("messageId", challengeData.getString(0))
            .put("interpreterJavascript", JSONObject()
                .put("privateDoNotAccessOrElseSafeScriptWrappedValue", safeScript ?: JSONObject.NULL)
                .put("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", trustedUrl ?: JSONObject.NULL))
            .put("interpreterHash", challengeData.getString(3))
            .put("program", challengeData.getString(4))
            .put("globalName", challengeData.getString(5))
            .put("clientExperimentsStateBlob", challengeData.getString(7))
            .toString()
    }

    fun parseIntegrityTokenData(rawIntegrityTokenData: String): Pair<String, Long> {
        val data = JSONArray(rawIntegrityTokenData)
        return base64ToU8(data.getString(0)) to data.getLong(1)
    }

    fun stringToU8(identifier: String): String = newUint8Array(identifier.toByteArray(Charsets.UTF_8))

    fun u8ToBase64(poToken: String): String {
        val bytes = poToken.split(',').map { it.trim().toInt().toByte() }.toByteArray()
        return Base64.getUrlEncoder().encodeToString(bytes)
    }

    private fun firstString(array: JSONArray?): String? {
        if (array == null) return null
        for (i in 0 until array.length()) {
            val value = array.opt(i)
            if (value is String) return value
        }
        return null
    }

    private fun descramble(scrambledChallenge: String): String {
        return base64ToByteArray(scrambledChallenge)
            .map { (it.toInt() + 97).toByte() }
            .toByteArray().toString(Charsets.UTF_8)
    }

    private fun base64ToU8(base64: String): String = newUint8Array(base64ToByteArray(base64))

    private fun newUint8Array(contents: ByteArray): String =
        "new Uint8Array([" + contents.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"

    private fun base64ToByteArray(value: String): ByteArray {
        val normalized = value.replace('-', '+').replace('_', '/').replace('.', '=')
        return Base64.getMimeDecoder().decode(normalized)
    }
}
