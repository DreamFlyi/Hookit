package com.dreamfly.hookit.core

/** Enum names are wire identifiers. Display text may change independently. */
enum class CustomExtension(val group: String, val title: String, val description: String) {
    ALGORITHMS("算法分析", "消息摘要", "按算法统计摘要更新、计算与重置，默认仅统计；可选记录输入、输出与调用栈"),
    MAC("算法分析", "消息认证码", "统计初始化、更新、计算与重置，默认仅统计；可选记录密钥、消息和结果"),
    CIPHER("算法分析", "加解密", "统计初始化、更新、附加数据、计算和密钥封装，默认仅统计；可选记录参数和结果"),
    SIGNATURE("算法分析", "数字签名与验签", "分别统计 Signature.sign 和 verify"),
    BASE64("算法分析", "Base64 编解码", "分别统计 Android Base64 的编码和解码"),
    DIALOG("界面", "对话框", "显示、隐藏、取消和关闭 Dialog"),
    POPUP("界面", "弹出窗口", "显示和关闭 PopupWindow"),
    TOAST("界面", "Toast 提示", "显示和取消 Toast"),
    CLICK("界面", "点击与长按", "View 的点击和长按方法调用"),
    ACTIVITY_NAVIGATION("界面", "页面启动", "Activity 发起的单页和多页启动调用"),
    CLIPBOARD("安全", "剪贴板访问", "查询、读取、写入和清空剪贴板的次数"),
    APP_SIGNATURE("安全", "签名读取", "读取应用签名证书及签名历史的次数"),
    SENSORS("安全", "传感器监听", "注册与移除传感器监听器的次数"),
    NETWORK("网络", "URL 连接", "统计 URL.openConnection 调用，详细记录可包含请求地址"),
    WEBVIEW_NAVIGATION("WebView", "页面加载与导航", "加载网页、提交页面数据、刷新、前进与后退"),
    WEBVIEW_SCRIPT("WebView", "脚本与 Java 接口", "执行脚本、添加和移除 JavaScript 接口的次数"),
    JSON("其他", "JSON 操作", "解析、读取、写入和序列化操作的次数"),
    APP_FILES("其他", "应用私有文件", "通过 Context 打开或删除私有文件的次数"),
    ACTIVITY_LIFECYCLE("其他", "页面结束", "Activity 请求关闭页面或任务的次数"),
    APP_LIFECYCLE("界面", "应用与页面生命周期", "应用低内存回调及页面启动、前台、离开和销毁"),
    INTENT_DISPATCH("界面", "Intent 分发", "统计启动服务、绑定服务和发送广播，详细记录可包含 Intent 与 extras"),
    CONTACT_ACCESS("安全", "联系人访问", "仅统计系统联系人 Provider 的访问次数，不读取联系人或查询参数"),
    DEVICE_SETTINGS("安全", "调试设置查询", "仅统计应用查询 ADB 与开发者设置的次数，不读取或改写设置值"),
    NETWORK_STATUS("网络", "网络与 VPN 状态查询", "统计主动网络、网络能力和 VPN 传输类型查询，不改变网络状态"),
    FILE_OPERATIONS("其他", "文件创建与删除", "统计 File 的创建、删除、重命名及目录操作，详细记录可包含路径"),
    FILE_STREAMS("其他", "文件流与资源访问", "统计文件流读写和 AssetManager 访问，文件内容预览需单独配置"),
    PROCESS_EXIT("其他", "退出进程请求", "统计 Runtime.exit 和向本进程发出的结束请求；进程立即退出时可能来不及写日志"),
    CANCEL_DIALOG("界面控制", "允许取消对话框", "允许返回键和点击外部取消，跳过新注册的取消、关闭与显示监听器"),
    CANCEL_POPUP("界面控制", "允许取消弹出窗口", "使 PopupWindow 可聚焦并允许点击外部关闭"),
    BLOCK_POPUP("界面控制", "按规则拦截弹窗", "按文字关键词或资源 ID 拦截 Dialog 与 PopupWindow；请先配置匹配规则"),
    WEB_DEBUG("WebView", "开启网页调试", "仅在所选目标进程启用 WebView 远程调试；关闭后重启应用彻底恢复"),
    BLOCK_CLIPBOARD_READ("隐私控制", "禁止读取剪贴板", "返回空剪贴板并隐藏可用状态，不改动系统剪贴板"),
    BLOCK_CLIPBOARD_WRITE("隐私控制", "过滤剪贴板写入", "关键词命中时阻止写入；规则为空时阻止所有写入与清空"),
    BLOCK_CONTACTS("隐私控制", "禁止读取联系人", "联系人查询返回带请求列的空游标，不影响其他内容提供者"),
    DISABLE_MOTION_SENSORS("传感器控制", "禁用摇一摇传感器", "过滤加速度、陀螺仪和线性加速度，并拒绝对应监听注册"),
    DISABLE_SPORT_SENSORS("传感器控制", "禁用运动传感器", "进一步过滤重力、旋转向量、计步器和步数检测器"),
    HIDE_ADB("环境控制", "模拟 ADB 关闭", "只改变目标应用读取 ADB 设置的结果，不修改设备设置"),
    HIDE_VPN("环境控制", "模拟非 VPN 网络", "隐藏 VPN 能力和常见隧道接口名称，不断开实际 VPN"),
    SPOOF_SIGNATURE("环境控制", "替换签名读取结果", "按包名替换 Java 签名查询；不会修改 APK 或系统验签，请配置完整证书"),
    BLOCK_ACTIVITY_FINISH("退出控制", "拦截页面结束", "阻止 finish、finishAffinity 和 finishAndRemoveTask；可能影响正常导航"),
    BLOCK_SYSTEM_EXIT("退出控制", "拦截进程退出", "阻止 Runtime.exit 与 halt 请求"),
    BLOCK_PROCESS_KILL("退出控制", "拦截结束进程请求", "阻止目标应用发出的全部 killProcess 请求，包括本进程和其他 PID"),
    CRASH_RECORD("退出控制", "记录未捕获异常", "记录线程与异常后继续交给原处理器，不吞掉崩溃"),
    HOT_FIX("热修复", "加载 DEX 补丁", "校验 SHA-256 后以内存 DEX 前置加载；仅影响尚未加载的类，关闭后需重启"),
    HOOK_TIP("其他", "显示扩展启动提示", "扩展安装完成后在目标应用显示一次提示");

    val isControl get() = ordinal >= CANCEL_DIALOG.ordinal

    val logCategory get() = if (this in algorithmFamilies) Contract.ALGORITHM_LOG_CATEGORY else Contract.EXTENSION_LOG_CATEGORY

    companion object {
        val algorithmFamilies: Set<CustomExtension> = setOf(ALGORITHMS, MAC, CIPHER, SIGNATURE, BASE64)
        private val byName = entries.associateBy { it.name }
        fun fromWire(name: String) = byName[name]
    }
}
