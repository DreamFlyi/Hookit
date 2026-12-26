package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.HookRecovery
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * WPS Office 26.12.1 本地 Pro+ 与国际版权益作答。
 *
 * 一条共享商品表根同时覆盖两条本地数据链：
 *
 *   A. PrivilegeAssembly / KPrivilege —— `vip_pro_plus` 等级体系与特权查询。
 *   B. EnVasPrivilegeUtil           —— `d()/f()/g(String)` 从商品表派生
 *                                      `wps_pro_vip` / `wps_premium_vip` 等国际版权益。
 *
 * 国际版权益列表不再单独 Hook：26.12.1 把列表方法从 `b()` 改名为 `d()` 后，列表内容
 * 由共享商品表根直接派生。逐项门禁随短名迁移到 `g(String)`，并按类形状适配后续改名。
 *
 * 数据与回调需要遵守宿主契约：
 *
 *  - **数据**：A 链的 DTO 被混淆成单字母字段，但保留 Gson 注解，字段靠 `@SerializedName`
 *    绑定（`merchandises` / `server_time` / `sku_key` / `value` / `cache_available`…）。
 *    喂单字母 JSON 只会解出全零对象，所以这里直接按字段写值。
 *    B 链读取同一份商品表，国际版权益 SKU 与 Pro+ 等级 SKU 一并写入，避免双链口径漂移。
 *  - **回调**：`pb4.h` / `KPrivilege.g` 带 `PrivilegeListener`，`IPrivilege.b` 的结果只从
 *    `b(Map)` 交付。替换方法却不回调，调用方会一直等——所以按接口名精确调用，
 *    绝不靠"只有一个参数"去猜（`IdentityCallback` 同时有 `onSucceed` 与 `onFailed`）。
 *
 * 服务器判权的功能（转换、OCR、云容量、真实订阅状态）不在这里，也不在这里承诺。
 */
internal class WpsUnlock(private val config: AppProfile, private val loader: ClassLoader, private val failed: () -> Unit) {
    private val active = AtomicBoolean(config.packageName == PACKAGE)
    private val callbacks = ConcurrentHashMap<String, Method>()
    private val types = ConcurrentHashMap<String, Class<*>>()
    private val allocator = Allocator()

    fun disable() = active.set(false)

    fun matches(id: String) = id.startsWith("wps-")

    /** Returns null when the rule should keep the host result. */
    fun invoke(id: String, receiver: Any?, args: Array<Any?>, original: () -> Any?): Any? {
        if (!active.get()) return original()
        // Resolve and validate the adapter before entering application callbacks. Once a callback
        // starts, its side effects and exceptions belong to the host and must never trigger a
        // fallback to the original method (which could deliver the same callback a second time).
        var delivery: (() -> Unit)? = null
        val result = HookRecovery.invoke(original, failed) { proceed ->
            when (id) {
                // ---- A 链数据 ----
                "wps-merchandises" -> merchandises().also {
                    delivery = privilegeDelivery(args.getOrNull(1), it)
                }
                "wps-cache-merchandises" -> merchandises()
                "wps-identity-async" -> { delivery = privilegeDelivery(args.getOrNull(1), merchandises()); null }
                "wps-privileges" -> privileges(args).also { delivery = privilegeDelivery(args.getOrNull(2), it) }
                "wps-cache" -> privilege()

                // ---- A 链身份 ----
                "wps-member-list" -> memberLevels()
                "wps-member-levels" -> memberLevels()
                "wps-identity-callback" -> { delivery = identityDelivery(args.getOrNull(0)); null }

                else -> proceed()
            }
        }
        delivery?.invoke()
        return result
    }

    // ---- A 链数据 ----

    /** `getAllMemberList` 的返回就是 SKU 列表；两个条目语义不同，必须都在。 */
    private fun memberLevels(): ArrayList<String> = arrayListOf(SENIOR, PACKAGE_SKU)

    private fun merchandises(): Any {
        val info = allocator.newInstance(type(MERCHANDISES))
        val items = ArrayList<Any>(2 + INTERNATIONAL_RIGHTS.size)
        // `type` 必须是 "vip"：`isLoginNotVipMember()` 只认未过期商品的 vip / company_vip，
        // 用 vip_pro_plus 当 type 会被判成"已登录但不是会员"。
        items += merchandise(SENIOR, TYPE_VIP, LABEL)
        items += merchandise(PACKAGE_SKU, PACKAGE_SKU, LABEL)
        // EnVasPrivilegeUtil.d()/f() 都只消费商品表中的未过期 SKU，因此国际版权益
        // 直接并入同一个根；未枚举的新 ID 由 EnVasPrivilegeUtil.g(String) 门继续放行。
        INTERNATIONAL_RIGHTS.forEach { items += merchandise(it, TYPE_VIP, LABEL) }
        write(info, "a", NOW())
        write(info, "b", items)
        return info
    }

    private fun merchandise(sku: String, type: String, name: String): Any {
        val item = allocator.newInstance(type(MERCHANDISE))
        write(item, "a", sku)
        write(item, "b", type)
        write(item, "c", name)
        write(item, "d", FAR_FUTURE)
        write(item, "e", 0L)
        return item
    }

    private fun privileges(args: Array<Any?>): HashMap<String, Any> {
        val names = (args.getOrNull(1) as? Array<*>)?.filterIsInstance<String>().orEmpty()
        val map = HashMap<String, Any>()
        names.forEach { map[it] = privilege() }
        return map
    }

    /** 功能门的判定是 `value > consumed`，缓存层还要求 `cache_available` 为真。 */
    private fun privilege(): Any {
        val value = allocator.newInstance(type(PRIVILEGE))
        write(value, "a", COUNT)
        write(value, "b", 0L)
        write(value, "c", true)
        write(value, "d", FAR_FUTURE)
        write(value, "e", false)
        return value
    }

    // ---- 宿主接口（按名字精确调用，不猜） ----

    private fun privilegeDelivery(listener: Any?, value: Any?): (() -> Unit)? {
        if (listener == null || value == null) return null
        val callback = callbacks.getOrPut("privilege") {
            type("cn.wps.api.PrivilegeListener").getMethod("b", Any::class.java)
        }
        callback.isAccessible = true
        require(callback.declaringClass.isInstance(listener)) { "PrivilegeListener 来自不兼容的 ClassLoader" }
        return { deliver(callback, listener, value) }
    }

    private fun identityDelivery(callback: Any?): (() -> Unit)? {
        if (callback == null) return null
        val target = callbacks.getOrPut("identity") {
            type("cn.wpsx.module.communication.vas.service.IPrivilegeAssembly\$IdentityCallback")
                .getMethod("onSucceed", String::class.java)
        }
        target.isAccessible = true
        require(target.declaringClass.isInstance(callback)) { "IdentityCallback 来自不兼容的 ClassLoader" }
        return { deliver(target, callback, IDENTITY) }
    }

    private fun deliver(method: Method, receiver: Any, value: Any?) {
        try { method.invoke(receiver, value) }
        catch (error: InvocationTargetException) { throw error.targetException }
    }

    // ---- 反射工具 ----

    private fun write(target: Any, name: String, value: Any) {
        fieldOf(target.javaClass, name).set(target, value)
    }

    private fun fieldOf(type: Class<*>, name: String): Field {
        try { return type.getField(name).apply { isAccessible = true } } catch (_: NoSuchFieldException) { }
        var current: Class<*>? = type
        while (current != null) {
            try { return current.getDeclaredField(name).apply { isAccessible = true } }
            catch (_: NoSuchFieldException) { current = current.superclass }
        }
        throw NoSuchFieldException(name)
    }

    private fun type(name: String): Class<*> = types.getOrPut(name) { Class.forName(name, false, loader) }

    /** 只有拷贝构造（`Privilege(CachePrivilege, Z)`），所以先试无参、再按字段布局分配。 */
    private class Allocator {
        private var unsafe: Any? = null

        fun newInstance(type: Class<*>): Any {
            runCatching { type.getDeclaredConstructor().apply { isAccessible = true }.newInstance() }
                .getOrNull()?.let { return it }
            val instance = runCatching {
                val target = unsafe ?: Class.forName("sun.misc.Unsafe")
                    .getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null).also { unsafe = it }
                target.javaClass.getMethod("allocateInstance", Class::class.java).invoke(target, type)
            }.getOrElse { throw IllegalStateException("无法分配 ${type.name}") }
            return checkNotNull(instance) { type.name }
        }
    }

    private companion object {
        const val PACKAGE = "cn.wps.moffice_eng"
        const val SENIOR = "vip_pro_plus"
        const val PACKAGE_SKU = "privilege_package"
        const val IDENTITY = "vip_pro_plus"
        const val TYPE_VIP = "vip"
        const val LABEL = "WPS Pro+"

        const val MERCHANDISES = "cn.wps.api.MerchandisesInfo"
        const val MERCHANDISE = "cn.wps.api.MerchandisesInfo\$Merchandise"
        const val PRIVILEGE = "cn.wps.api.Privilege"
        /** 2100-01-01；SDK 的到期比较一律当作"永不过期"。 */
        const val FAR_FUTURE = 4102416000000L
        const val COUNT = 999999L

        fun NOW(): Long = System.currentTimeMillis()

        /** 国际版权益 ID；`d()` Premium / `f()` Pro 或 Premium / `g(String)` 逐项门禁共用。 */
        val INTERNATIONAL_RIGHTS = arrayListOf(
            "wps_pro_vip", "wps_pro_vip_mobile",
            "wps_premium_vip", "wps_premium_vip_mobile",
            "wps_pro", "wps_premium",
            "wps_ai", "wps_ai_premium", "wps_ai_premium_mobile",
            "ai_spell_check", "ai_photos", "ai_parallel_translate", "ai_slides_premium",
            "wps_esign_premium",
        )
    }
}
