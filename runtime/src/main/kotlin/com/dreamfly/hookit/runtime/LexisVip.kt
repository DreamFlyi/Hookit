package com.dreamfly.hookit.runtime

import com.dreamfly.hookit.core.AppProfile
import com.dreamfly.hookit.core.HookRecovery
import java.lang.reflect.Field
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 不背单词的本地会员作答，以及服务端判定码的处理。
 *
 * 大部分读点是直接的布尔/整数替换。未登录时为空的特权对象有公开无参构造，
 * 运行时按字段补齐即可，不需要 Gson；该构造、setter 与字段已在脱壳 5.11.8 中复核。
 *
 * `dealAccountExpire(int, String)` 是服务端「你不对劲」判定的唯一落点：它先把会话清掉
 * （`setNoUser()` + `setUserId(null)`），再弹一个正文就是服务端原话的 AlertDialog。
 * 因此只拦弹窗没有用——账号已经被登出。这里只对破解版声明整条作答：
 *
 *   30175 / 0x75df  RESULT_NOT_LEGAL        「检测到破解版使用记录」
 *   30104 / 0x7598  RESULT_ACCOUNT_EXPIRE2 则保留宿主的真实会话失效处理。
 *
 * 其它判定码（退款、注销、清空账号、登录过期）继续走宿主逻辑，用户该看到的提示照旧。
 */
internal class LexisVip(private val config: AppProfile, private val loader: ClassLoader, private val failed: () -> Unit) {
    private val active = AtomicBoolean(config.packageName == PACKAGE)
    private val types = ConcurrentHashMap<String, Class<*>>()

    fun disable() = active.set(false)

    fun matches(id: String) = id.startsWith("lexis-")

    fun invoke(id: String, args: Array<Any?>, original: () -> Any?): Any? {
        if (!active.get()) return original()
        return HookRecovery.invoke(original, failed) { proceed ->
            when (id) {
                "lexis-tamper-dialog" -> if (tamperVerdict(args.getOrNull(0))) null else proceed()
                "lexis-privileges-bbvip" -> proceed() ?: forgedPrivilege()
                else -> proceed()
            }
        }
    }

    private fun tamperVerdict(code: Any?) = code is Int && code in VERDICTS
    /** 单例：同一进程里每次调用都拿到同一个特权对象，避免实例身份抖动带来的状态不一致。 */
    @Volatile private var forged: Any? = null

    private fun forgedPrivilege(): Any = forged ?: synchronized(this) {
        forged ?: buildPrivilege().also { forged = it }
    }

    private fun buildPrivilege(): Any {
        val type = types.getOrPut(PRIVILEGE) { Class.forName(PRIVILEGE, false, loader) }
        val instance = type.getDeclaredConstructor().newInstance()
        type.getMethod("setExpire_date", Long::class.javaPrimitiveType).invoke(instance, EXPIRY)
        type.getMethod("setBegin_time", Long::class.javaPrimitiveType).invoke(instance, 0L)
        type.getMethod("setIsGranted", Int::class.javaPrimitiveType).invoke(instance, 1)
        // `trial` and `user_type` are only exposed through getters in this build.
        field(type, "trial").apply { isAccessible = true }.setInt(instance, 0)
        field(type, "user_type").apply { isAccessible = true }.setInt(instance, 1)
        return instance
    }

    private fun field(type: Class<*>, name: String): Field {
        var current: Class<*>? = type
        while (current != null) {
            try { return current.getDeclaredField(name) }
            catch (_: NoSuchFieldException) { current = current.superclass }
        }
        throw NoSuchFieldException(name)
    }

    private companion object {
        const val PACKAGE = "cn.com.langeasy.LangEasyLexis"
        const val PRIVILEGE = "cn.com.langeasy.LangEasyLexis.bean.Privileges\$Privilege"
        const val EXPIRY = 4102416000000L
        /**
         * 只处理 RESULT_NOT_LEGAL（30175，破解版声明）。
         *
         * RESULT_ACCOUNT_EXPIRE2（30104）**故意不拦**：它表示服务端已判定该会话无效，拦下来只会
         * 让本地显示"还登录着"、而所有在线接口（柯林斯、真题、近义…）继续失败。交给宿主，
         * 让它清会话、回登录页，重新登录后 token 才是真的。
         */
        const val NOT_LEGAL = 0x75df
        val VERDICTS = setOf(NOT_LEGAL)
    }
}
