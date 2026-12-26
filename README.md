# Hookit

Realize What your Want

## 简介

Hookit 是一个基于 [YukiHook](https://github.com/HighCapable/YukiHook) 构建的Android Hook平台，支持对Android应用进行自定义Java Hook，同时应用内置常用APP预设，以及基础算法分析功能，并提供基础的反检测功能，旨在打造高效便捷且易用的Hook平台

## 功能介绍

### 预设

详细内容请自行阅览源码或在APP中查看

### 自定义

支持通过方法签名对指定应用的 Java 方法进行 Hook，包括`拦截执行`、`记录/修改参数`和`修改返回值`

### 高级扩展

对常用 Java 实现进行调用栈记录以及个性化调整，包括`算法分析`、`界面分析`以及`环境分析`和`权限管理`
更多详细内容请自行阅览源码或在APP中查看

### 隐蔽性

对常规 Hook 检测进行对抗，可能导致暴露更多痕迹和应用崩溃，按需启用

## 快速开始

需要运行 Android 12 或更新版本的 ARM 设备（`arm64-v8a` 或 `armeabi-v7a`）。安装并激活Hookit后，在 `预设` 和 `自定义` 界面设置你的Hook

## 隐蔽性测试

原生文件、内存列表与库枚举过滤需要在目标应用的隐蔽性设置中单独开启。启动时先同步应用已选择的环境策略，再异步观察最新配置和安装应用规则；未选择或排除的进程不会因此启用原生过滤。

支持 Native API v2 的框架通过加载通知刷新新库的导入表；没有握手时由同一个运行时 worker 定期刷新，不再额外 Hook Java Runtime 的两个加载方法。通知遇到锁竞争时记录待处理请求，由 worker 补偿刷新；无通知轮询只能在稍后生效，不能覆盖库构造函数或首次原生调用前的窗口。导入表写入只允许非执行数据页，ARM32 REL 和 ARM64 RELA 分别解析。

2026-12-25 报告中的 124 个应用包名均已覆盖，并补入实际命中的 BetterVia（`com.jiguro.bettervia`）与 MT 管理器 Plus（`bin.mt.plus`，报告中 UID 10325）。内置名单与自定义包名合并后排除目标应用自身。

早期 NativeActivity、库构造函数以及直接系统调用仍可能先于策略生效或绕过视图过滤。`Runtime Heap unavailable` 只表示采样覆盖不足，不代表堆字节已清除。`libart.so` 执行字节差异需要在同一设备上对照模块作用域、其他模块和新报告定位；Hookit 不自动恢复 ART 指令或改写活堆。本地测试与构建通过也不能替代设备上的冷启动复测。

WPS Office 26.12.1（1661）起把国际版权益列表并入共享的商品表根，不再单独 Hook 混淆短名 `EnVasPrivilegeUtil.b()`；逐项功能门改为 `(String)Z` 类形状适配，后续 R8 改名仍可重新定位。

## 应用内适配提醒

版本或预设配置变化的自动适配提示显示在目标应用当前恢复的 Activity 中；Hookit 内仅显示用户主动打开的适配任务。选择“忽略”后当前目标进程会话不再提示；“不再提示”按应用保存，直到在该应用高级设置中重新开启“应用内适配提醒”。这两项只影响提示，指纹不匹配的规则仍暂停。后台切换不等同于忽略，返回目标应用后可继续处理。

不背单词 5.11.14（381）的命名方法已用用户提供的脱壳 APK 核对，该准确版本使用现有同版本签名路径，其他版本仍要求扫描；签名和安装内容指纹继续校验。YouTube 21.49 以后删除旧 Premium offer View，独立测量规则已合并到 Premium 组件过滤开关；旧 View 仅在实际存在时安装可选辅助 Hook。

## 构建

macOS / Linux

```sh
sh ./gradlew :app:assembleDebug
```

Windows

```powershell
.\gradlew.bat :app:assembleDebug
```

## 代码

| 模块 | 内容 |
| --- | --- |
| [app](app) | 管理界面、配置和模块入口 |
| [core](core) | 规则模型、预设和通用逻辑 |
| [platform](platform) | Android 平台接口和进程间通信协议 |
| [adapter-dexkit](adapter-dexkit) | DexKit 扫描与预设匹配 |
| [runtime](runtime) | 规则运行时和原生代码 |
| [demo-host](demo-host) | 本地测试应用 |

## 许可证

Hookit 使用 [GPL-3.0-only](LICENSE)
