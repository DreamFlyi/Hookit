package com.dreamfly.hookit.adapter.dexkit

import com.dreamfly.hookit.core.AppRule
import com.dreamfly.hookit.core.MethodSignature
import com.dreamfly.hookit.core.QqMusicTargets
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.FieldUsingType
import org.luckypray.dexkit.result.MethodData
import java.lang.reflect.Modifier

/** APK-only lookup. Every candidate still goes through ScanMatches' all-images uniqueness check. */
internal object QqMusicPresetResolver {
    fun locate(bridge: DexKitBridge, rule: AppRule): List<String>? {
        if (!QqMusicTargets.dynamic(rule)) return null
        val candidates = when (rule.id) {
            in QqMusicTargets.bannerMarkers -> bridge.findMethod {
                searchPackages(QqMusicTargets.BANNER_PACKAGE.removeSuffix("."))
                matcher {
                    paramCount(5)
                    returnType(rule.query.returnType)
                    usingStrings("RecBannerQueueMgr", QqMusicTargets.bannerMarkers.getValue(rule.id))
                }
            }
            "music-free", "music-free-icon" -> modeGetters(bridge, if (rule.id == "music-free") "c" else "v")
            "music-header" -> bridge.findMethod {
                searchPackages(QqMusicTargets.HEADER_PACKAGE.removeSuffix("."))
                matcher {
                    paramTypes("boolean")
                    returnType("void")
                    usingStrings(QqMusicTargets.LOGO_ASSET)
                }
            }
            else -> emptyList()
        }
        return candidates.filter { method ->
            method.isMethod && !Modifier.isAbstract(method.modifiers) && !Modifier.isNative(method.modifiers) &&
                !Modifier.isStatic(method.modifiers) &&
                QqMusicTargets.accepts(rule.id, MethodSignature.parse(method.descriptor))
        }.map { it.descriptor }.distinct()
    }

    private fun modeGetters(bridge: DexKitBridge, fieldName: String): List<MethodData> {
        val managers = bridge.findClass {
            searchPackages(QqMusicTargets.MODE_PACKAGE.removeSuffix("."))
            matcher { usingStrings("VipEarningModeManager", "updateVipEntranceViewLocation, from : ") }
        }
        return managers.flatMap { manager ->
            manager.findMethod { matcher { paramCount(0); returnType("boolean") } }
                .filter { method ->
                    // Observed in 7408 and 7608: a two-instruction static-boolean getter.
                    // The name may change, but unrelated boolean state and mutators must never match.
                    method.opCodes == listOf(0x63, 0x0f) && method.usingFields.singleOrNull()?.let { use ->
                        use.usingType == FieldUsingType.Read && use.field.className == manager.name &&
                            use.field.name == fieldName && use.field.typeName == "boolean" && Modifier.isStatic(use.field.modifiers)
                    } == true && method.callers.any { caller ->
                        caller.className == "${QqMusicTargets.MODE_PACKAGE}VipEarningModeEntranceView" ||
                            caller.className == "${QqMusicTargets.MODE_PACKAGE}VipEarningModeEntrancePagView"
                    }
                }
        }
    }
}
