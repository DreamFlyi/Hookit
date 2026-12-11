package com.dreamfly.hookit.core

import org.junit.Assert.*
import org.junit.Test

class PresetRefreshTest {
    @Test fun aMovedClipboardListenerRetainsTheClickContract() {
        val rule = PresetCatalog.find("com.baidu.input_mi")!!.rules.single { it.id == "clipboard-save" }
        val plan = PresetCompatibility.plan(rule)
        assertTrue(plan.accepts(rule.query, rule.query.copy(className = "another.synthetic.SaveListener")))
        assertFalse(plan.accepts(rule.query, rule.query.copy(methodName = "onDismiss")))
        assertFalse(plan.accepts(rule.query, rule.query.copy(parameters = listOf("android.view.View"))))
        assertTrue(plan.anchors.contains("您输入的内容太长哦~"))
    }

    @Test fun renamedRecipesKeepDisabledSwitchesAndDiscardOldDescriptorsDuringMigration() {
        for (pkg in listOf("com.baidu.input_mi", "com.clover.daysmatter", "com.intsig.camscanner")) {
            val recipe = PresetCatalog.find(pkg)!!.rules.first { it.id in setOf("clipboard-save", "days-truth", "cam-new-card") }
            val old = recipe.copy(enabled = false, query = recipe.query.copy(className = "legacy.OldOwner"),
                descriptor = "Llegacy/OldOwner;->read()Z")
            val profile = AppProfile(pkg, rules = listOf(old))
            val migrated = PresetCatalog.migrateRetired(profile).rules.single()
            assertEquals(recipe.query, migrated.query)
            assertFalse(migrated.enabled)
            assertNull(migrated.descriptor)
        }
    }
}
