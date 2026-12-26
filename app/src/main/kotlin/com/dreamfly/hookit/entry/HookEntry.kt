package com.dreamfly.hookit.entry

import com.dreamfly.hookit.adapter.lsposed.HostFramework
import com.dreamfly.hookit.core.Contract
import com.dreamfly.hookit.runtime.RuntimeLog
import com.highcapable.yukihookapi.YukiHook
import com.highcapable.yukihookapi.annotation.xposed.YukiHookLibXposedEntry
import com.highcapable.yukihookapi.hook.factory.encase
import com.highcapable.yukihookapi.hook.xposed.YukiHookXposedModule
import com.highcapable.yukihookapi.hook.xposed.bridge.event.registerFrameworkEvents
import com.highcapable.yukihookapi.hook.xposed.bridge.event.v101.onModuleLoaded

@YukiHookLibXposedEntry(
    minApiVersion = 102,
    targetApiVersion = 102,
    scope = [
        "com.tencent.qqmusic",
        "com.tencent.androidqqmail",
        "com.baidu.input_mi",
        "com.intsig.camscanner",
        "com.clover.daysmatter",
        "cn.wps.moffice_eng",
        "cn.com.langeasy.LangEasyLexis",
        "com.twitter.android",
        "com.google.android.youtube",
    ],
    staticScope = false,
    nativeEntries = ["libhookit.so", "libimgmap.so"],
)
class HookEntry : YukiHookXposedModule {
    override fun onInit() {
        YukiHook.Config.debug = false
        YukiHook.Config.dataChannel = false
        registerFrameworkEvents {
            onModuleLoaded { param ->
                if (param.processName != Contract.MANAGER_PACKAGE && param.processName != "android") {
                    HostFramework.attach(this)
                    HostBootstrap.frameworkReady()
                }
            }
        }
    }
    override fun onHook() = encase {
        if (!isFirstApplication || packageName == Contract.MANAGER_PACKAGE || packageName == "android") return@encase
        val moduleApk = module.sourceDir
        val loader = hostClassLoader
        // 壳应用（s.h.e.l.l / 爱加密）不保证回调 Application 生命周期，甚至可能让生命周期注册抛异常。
        // 兜底线程必须先于任何框架注册启动：否则异常会跳出 onHook，YukiHook 把模块标记为未初始化，
        // onModuleLoaded 不再回调，HostFramework 拿不到远程配置句柄，管理器就永远停在「等待宿主」。
        HostBootstrap.fallback(moduleApk)
        runCatching {
            registerAppLifecycle(throwToHostOnFailure = false) {
                attachBaseContext { context, attached ->
                    if (!attached) return@attachBaseContext
                    HostBootstrap.attach(context, context.classLoader ?: loader ?: return@attachBaseContext, moduleApk)
                }
                onCreate {
                    HostBootstrap.attach(this, classLoader ?: loader ?: return@onCreate, moduleApk)
                }
            }
        }.onFailure { error ->
            RuntimeLog.write("宿主生命周期注册失败，改用 ApplicationThread 兜底：${error.javaClass.simpleName}: ${error.message}")
        }
    }
}
