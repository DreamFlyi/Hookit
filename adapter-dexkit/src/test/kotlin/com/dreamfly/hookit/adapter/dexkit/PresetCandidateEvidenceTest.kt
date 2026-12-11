package com.dreamfly.hookit.adapter.dexkit

import org.junit.Assert.*
import org.junit.Test

class PresetCandidateEvidenceTest {
    @Test fun distinguishesMemoryAndDiskMethodsWithIdenticalSignatures() {
        assertTrue(PresetCandidateEvidence.memoryMerchandises(listOf(
            "Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;",
            "Lcn/wps/kprivilege/impl/CacheData;->a(Z)Ljava/lang/Object;",
            "Lcn/wps/kprivilege/impl/CacheMgr;->n(Ljava/lang/String;Z)Lcn/wps/api/MerchandisesInfo;")))
        assertFalse(PresetCandidateEvidence.memoryMerchandises(listOf(
            "Lcn/wps/moffice/persistence/MMKVSharedPreferences;->getString(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
            "Lcom/google/gson/Gson;->fromJson(Ljava/lang/String;Ljava/lang/reflect/Type;)Ljava/lang/Object;")))
        assertFalse(PresetCandidateEvidence.memoryMerchandises(listOf(
            "Ljava/util/Map;->get(Ljava/lang/Object;)Ljava/lang/Object;")))
    }
}
