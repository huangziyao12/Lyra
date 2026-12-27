package com.yunting.app

import android.util.Base64
import org.json.JSONObject
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 网易云 weapi 参数加密。算法与官方 Web 客户端一致：
 * AES-CBC 两次 + 无填充 RSA（仅 modPow）。
 */
object Crypto {
    private const val IV = "0102030405060708"
    private const val PRESET_KEY = "0CoJUm6Qyw8W8jud"
    private const val PUB_KEY = "010001"
    private const val MODULUS =
        "00e0b509f6259df8642dbc35662901477df22677ec152b5ff68ace615bb7b725152b3ab17a876aea8a5aa76d2e417629ec4ee341f56135fccf695280104e0312ecbda92557c93870114af6c9d05c4f7f0c3685b7a46bee255932575cce10b424d813cfe4875d3e82047b97ddef52741d546b8e289dc6935b3ece0462db0a22b8e7"

    private fun aes(text: String, key: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "AES"),
            IvParameterSpec(IV.toByteArray(StandardCharsets.UTF_8)),
        )
        return Base64.encodeToString(cipher.doFinal(text.toByteArray(StandardCharsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun rsa(text: String): String {
        val bytes = text.toByteArray(StandardCharsets.UTF_8).reversedArray()
        val value = BigInteger(1, bytes)
        val mod = BigInteger(MODULUS, 16)
        val exponent = BigInteger(PUB_KEY, 16)
        return value.modPow(exponent, mod).toString(16).padStart(256, '0')
    }

    private fun randomKey(): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val rnd = ThreadLocalRandom.current()
        val sb = StringBuilder(16)
        repeat(16) { sb.append(chars[rnd.nextInt(chars.length)]) }
        return sb.toString()
    }

    fun weapi(obj: JSONObject): Pair<String, String> {
        val text = obj.toString()
        val key = randomKey()
        val params = aes(aes(text, PRESET_KEY), key)
        return params to rsa(key)
    }

    fun anonymousUsername(deviceId: String): String {
        val key = "3go8&\$8*3*3h0k(2)2"
        val xored = StringBuilder(deviceId.length)
        for (i in deviceId.indices) {
            xored.append((deviceId[i].code xor key[i % key.length].code).toChar())
        }
        val digest = MessageDigest.getInstance("MD5")
            .digest(xored.toString().toByteArray(StandardCharsets.UTF_8))
        val hash = Base64.encodeToString(digest, Base64.NO_WRAP)
        return Base64.encodeToString(
            "$deviceId $hash".toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP,
        )
    }

    fun md5(text: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(text.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format(Locale.US, "%02x", b))
        return sb.toString()
    }
}
