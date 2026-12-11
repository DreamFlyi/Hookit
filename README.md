# Hookit

Realize What your Want

## 这是什么

Hookit 是一个基于 [YukiHook](https://github.com/HighCapable/YukiHook) 构建的Android Hook平台，支持对Android应用进行自定义Java Hook，同时应用内置常用APP预设，以及基础算法分析功能，并提供基础的反检测功能，旨在打造高效便捷且易用的Hook平台

## 快速开始

需要运行 Android 12 或更新版本的 ARM 设备（`arm64-v8a` 或 `armeabi-v7a`）。安装并激活Hookit后，在 `预设` 和 `自定义` 界面设置你的Hook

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
