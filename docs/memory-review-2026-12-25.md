# Memory 现场复核（2026-12-25）

## 现场观察

设备为 Redmi 2510DRK44C，Android 17 / API 37、ARM64。报告版本为 Duck Detector 2026.12.25-43d5693df6d8，Build 1221。报告仍列出 9 项 Memory 高风险信号，包括 libart 执行字节差异、ELF text CRC 不一致和 maps/smaps 异常。

使用设备 root 只读读取目标进程的 libart 可执行映射与同一设备的 backing ELF，比较 9,138,176 字节；观察到 107 个不同字节，分布于 7 个入口的 16 字节窗口。没有向进程内存写入数据，也没有修改检测器。

| libart 文件偏移 | 观察 |
| --- | --- |
| 0x230418 | 入口替换为 ADRP / ADD / BR X17 / NOP |
| 0x3ed8fc | 同上；ELF 可识别符号为 Class::SetStatus |
| 0x50bd00 | 同上 |
| 0x65f844 | 同上 |
| 0x67dde8 | 同上 |
| 0x685ab8 | 同上 |
| 0x8f7950 | 同上；ELF 可识别符号为 JitCodeCache::DoCollection |

七处跳转目标均落在同一匿名可执行映射。zygote 中也有该映射，但对应七处 ART 入口仍与 backing ELF 原始字节一致。这支持“子进程初始化阶段安装 ART Hook”的解释，不能单独证明由哪个模块或哪条规则触发。

backing libart SHA-256：`1d3040e5505af98d069f9bcbda6df74390c01466152aa58c0b09396932b81c28`。

这些是分时读取的现场快照，未暂停进程，不构成整个进程的原子内存快照。原始报告的 Early Heap 与 Runtime Heap 都是零区域、不可用；不能把它解释为堆中已无框架数据。报告中的 UID 10325 在 root 包管理器视图对应 MT 管理器包，而目标应用视图未关联该 UID；该差异同样不是 Hookit 单独归因证据。

## 本次处理

- 删除 native 加载刷新额外注册的 Runtime.load0 / loadLibrary0 两个 Java Hook。
- 有 Native API v2 通知时仅处理 pending；没有通知时复用已有 worker 定期请求扫描，晚到握手会切回 pending-only。
- 强制刷新与 pending 执行共用一个返回状态的 JNI，保留异常停用诊断；轮询统计日志限制为最多每 30 秒一次，错误即时报告。
- 保留仅重写非执行导入槽、REL/RELA 分别解析、失败请求不确认的保护。

Hookit 源码没有直接定位并写入这七个 ART 入口的路径。对活动 ART 回填文件字节可能破坏框架和运行时一致性，因此本次没有进行这类修改，也没有伪造检测器比较结果。

## DuckDetector 报告侧去重

DuckDetector 仓库同步修正了报告放大同一现场证据的方式：

- 单个可执行 PT_LOAD 被 `mprotect` / `MADV_DONTDUMP` 拆成多个 VMA 时，外部 ELF CRC 现在按 PT_LOAD 聚合成一条 finding，不再每个切片各计一条。
- smaps 私有拷贝差异、完整逐字节对比与 ELF CRC 指向同一 backing file 时，保留一条高强度 finding，其余证据折叠进 detail。
- 导出报告的 `Mapping` 块现在包含 `integrityOverview.findingRows`，避免 Quick Facts 计数大于可见行。
- 真实 libart 修改不会被静默隐藏；复测时若 ART Hook 仍在，预期仍为 Danger，但同一镜像只显示一条聚合信号。

## 尚未证实

此处记录的是改动前的设备现场证据。删除两个额外加载 Hook 可以减少 Hook 数量，但不保证框架初始化时的七处 ART 修改消失。最终 Memory 结果仍需相同模块作用域、相同其他模块配置下的新进程冷启动复测；测试或 APK 构建成功不能替代该验证。

## 新报告与当前边界

`duck_detector_report_2510DRK44C_20261225_072948.txt` 仍报告 9 项 Memory 高风险信号。原始 `art-diff-20261225.json` 中的跳转序列与本次现场复核一致，但报告本身没有提供跳板归属，因此不能据此断言七个入口均由 Hookit 或某个模块直接写入。现有 Native 实现只重定向非执行导入槽，不对这七个 ART 入口做行内 Hook；maps/smaps 改写也不等于恢复原始指令。

本次按用户要求不再新增真机验证步骤。源码改动、本地单测和构建结果只证明对应实现与回归约束；不会将框架或系统环境差异记录为已经消除的 Memory 信号。
