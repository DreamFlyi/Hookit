package com.dreamfly.hookit.core

/** Fixed labels only: provider-defined algorithm names never become log keys or wire values. */
object ExtensionAlgorithms {
    const val OTHER = "其他"
    private val digests = listOf("MD5", "SHA-1", "SHA-224", "SHA-256", "SHA-384", "SHA-512", "SHA-3", "SM3")
    private val macs = listOf("HmacMD5", "HmacSHA1", "HmacSHA224", "HmacSHA256", "HmacSHA384", "HmacSHA512", "HmacSHA3", "HmacSM3")
    private val ciphers = listOf("AES", "DES", "DESede", "RSA", "SM2", "SM4", "ChaCha20", "RC4", "PBE")
    private val signatures = listOf("RSA", "ECDSA", "DSA", "RSASSA-PSS", "Ed25519", "Ed448")
    val families = setOf(CustomExtension.ALGORITHMS, CustomExtension.MAC, CustomExtension.CIPHER, CustomExtension.SIGNATURE)

    fun choices(feature: CustomExtension): List<String> = when (feature) {
        CustomExtension.ALGORITHMS -> digests + OTHER
        CustomExtension.MAC -> macs + OTHER
        CustomExtension.CIPHER -> ciphers + OTHER
        CustomExtension.SIGNATURE -> signatures + OTHER
        else -> emptyList()
    }

    fun classify(feature: CustomExtension, raw: String?): String {
        if (raw == null || raw.length !in 1..64) return OTHER
        val key = raw.trim().uppercase(java.util.Locale.ROOT)
        val compact = key.replace("-", "")
        return when (feature) {
            CustomExtension.ALGORITHMS -> when (compact) {
                "MD5" -> "MD5"
                "SHA", "SHA1" -> "SHA-1"
                "SHA224" -> "SHA-224"
                "SHA256" -> "SHA-256"
                "SHA384" -> "SHA-384"
                "SHA512", "SHA512/224", "SHA512/256" -> "SHA-512"
                "SHA3224", "SHA3256", "SHA3384", "SHA3512" -> "SHA-3"
                "SM3" -> "SM3"
                else -> OTHER
            }
            CustomExtension.MAC -> when (compact) {
                "HMACSHA3224", "HMACSHA3256", "HMACSHA3384", "HMACSHA3512" -> "HmacSHA3"
                else -> macs.firstOrNull { it.equals(compact, ignoreCase = true) } ?: OTHER
            }
            CustomExtension.CIPHER -> when (key.substringBefore('/')) {
                "DESEDE", "TRIPLEDES", "3DES" -> "DESede"
                "CHACHA20", "CHACHA20-POLY1305" -> "ChaCha20"
                "ARCFOUR", "RC4" -> "RC4"
                else -> if (key.startsWith("PBEWITH")) "PBE"
                    else ciphers.firstOrNull { it.equals(key.substringBefore('/'), ignoreCase = true) } ?: OTHER
            }
            CustomExtension.SIGNATURE -> when {
                key == "RSASSA-PSS" || key.endsWith("WITHRSA/PSS") -> "RSASSA-PSS"
                key == "RSA" || key.endsWith("WITHRSA") -> "RSA"
                key == "ECDSA" || key.endsWith("WITHECDSA") -> "ECDSA"
                key == "DSA" || key.endsWith("WITHDSA") -> "DSA"
                key == "ED25519" -> "Ed25519"
                key == "ED448" -> "Ed448"
                else -> OTHER
            }
            else -> OTHER
        }
    }
}
