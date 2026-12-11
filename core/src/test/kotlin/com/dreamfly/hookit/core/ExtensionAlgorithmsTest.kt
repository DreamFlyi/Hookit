package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class ExtensionAlgorithmsTest {
    @Test fun algorithmFamiliesNormalizeToFixedLabels() {
        assertEquals("SHA-3", ExtensionAlgorithms.classify(CustomExtension.ALGORITHMS, "SHA3-256"))
        assertEquals("SM3", ExtensionAlgorithms.classify(CustomExtension.ALGORITHMS, "sm3"))
        assertEquals("HmacSHA3", ExtensionAlgorithms.classify(CustomExtension.MAC, "HMAC-SHA3-512"))
        assertEquals("DESede", ExtensionAlgorithms.classify(CustomExtension.CIPHER, "3DES/CBC/PKCS5Padding"))
        assertEquals("PBE", ExtensionAlgorithms.classify(CustomExtension.CIPHER, "PBEWithHmacSHA256AndAES_128"))
        assertEquals("ChaCha20", ExtensionAlgorithms.classify(CustomExtension.CIPHER, "ChaCha20-Poly1305"))
        assertEquals(ExtensionAlgorithms.OTHER, ExtensionAlgorithms.classify(CustomExtension.ALGORITHMS, "private"))
    }

    @Test fun filtersRoundTripAndOlderProfilesDefaultToAllAlgorithms() {
        val feature = CustomExtension.CIPHER
        val base = AppProfile("com.example.app", enabled = true, enabledExtensions = setOf(feature))
        val filtered = base.withExtensionAlgorithms(feature, setOf("AES", "SM4"))
        assertEquals(filtered, ProfileCodec.decode(ProfileCodec.encode(filtered)))
        assertEquals(base, ProfileCodec.decode(ProfileCodec.encode(filtered, 7)))
        assertEquals(filtered.extensionAlgorithms, filtered.withExtension(feature, false).extensionAlgorithms)
        assertEquals(base, filtered.withExtensionAlgorithms(feature, ExtensionAlgorithms.choices(feature).toSet()))
        assertThrows(IllegalArgumentException::class.java) { base.withExtensionAlgorithms(feature, emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { base.withExtensionAlgorithms(feature, setOf("provider-private")) }
        assertThrows(IllegalArgumentException::class.java) { base.withExtensionAlgorithms(CustomExtension.JSON, setOf("AES")) }
    }
}
