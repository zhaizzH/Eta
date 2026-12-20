# 适配与移植声明 / Port Notice

本仓库是 [Eta](https://github.com/Mangi-11/Eta) 的**非官方社区移植分支**，不是上游官方发布版本。

## 上游与版权

- 上游仓库：<https://github.com/Mangi-11/Eta>
- 原作者：蛮吉（[Mangi-11](https://github.com/Mangi-11)），Copyright © 2026 Mangi-11
- 本分支基于上游 `upstream/main`（截至 2026-12-20，合入提交 `87a9f5c1`）并叠加面向 Android 10 的适配改动
- 许可证：GNU General Public License v3.0（GPL-3.0），完整条款见仓库根目录 [LICENSE](LICENSE)

本分支的修改部分同样以 GPL-3.0 发布。上游原有的版权声明与许可证声明均予以保留；分发本分支源码或二进制文件时，请遵守 GPL-3.0 的相关义务。

## 适配目标

- 机型：一加 7 Pro（OnePlus 7 Pro，型号 GM1910）
- 系统：Android 10（API 29）
- ROM：氢OS 10（HydrogenOS 10）

本分支的 `minSdk` 已下调至 29。当前适配与验证主要针对上述机型与系统组合，其他机型、系统版本或 ROM 上的行为未做保证。

## 本分支主要改动

适配相关提交可通过 `git log --grep '^port('` 查看，主要包括：

- **构建与安装**：允许在 Android 10 上构建与安装
- **兼容层**：降级 API 30–34 的接口调用，补充 Android 10 可用的兼容实现
- **系统入口与 Hook**：让 LSPosed 系统作用域钩子在 Android 10 上可用
- **语音与手势唤醒**：修复 Android 10 手势唤醒 Eta 助手回落给厂商助手的问题；按屏幕真实圆角裁剪唤醒动画；避免唤醒后误打开 Eta 主界面
- **终端**：修复 Android 10 上 shell 与 root 命令无法启动的问题
- **界面**：修复 Android 10 上的输入法遮挡与顶栏透字

## 商标与隶属关系

- 本分支与上游作者、一加（OnePlus）/ OPPO 及其关联公司不存在隶属、合作或官方授权关系。
- “Eta” 等名称与标识仅用于说明项目来源与适配目标，相关权利归其各自权利人所有。
- 本分支不代表上游作者立场，也不应被误认为是上游官方版本。

## 分发与免责声明

- 按照 GPL-3.0，分发本分支的 APK 或其他二进制文件时，必须同时提供或以有效方式向接收者提供对应的完整源代码；本仓库保持公开可获取。
- 本分支按“现状”提供，不附带任何明示或暗示的担保，包括但不限于适销性、特定用途适用性及不侵权担保。使用本分支所产生的风险由使用者自行承担。
- 若上游作者要求调整本分支的名称、标识或声明方式，将在合理范围内配合修改。

## English Summary

This repository is an unofficial community port of [Eta](https://github.com/Mangi-11/Eta) (Copyright © 2026 Mangi-11), adapted for the **OnePlus 7 Pro (GM1910) / Android 10 (API 29) / HydrogenOS 10**. It is not an official upstream release and is not affiliated with or endorsed by the upstream author or OnePlus/OPPO. Both the upstream project and the modifications in this fork are licensed under **GPL-3.0**; see [LICENSE](LICENSE). When distributing source code or binaries (including APKs), comply with GPL-3.0, including retaining copyright and license notices and making the corresponding source code available to recipients. The "Eta" name and marks identify the project origin only and remain the property of their respective owners. This fork is provided "as is", without warranty of any kind.

