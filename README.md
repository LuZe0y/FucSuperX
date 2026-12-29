# FucSuperX

[![Build](https://github.com/LuZe0y/FucSuperX/actions/workflows/build.yml/badge.svg)](https://github.com/LuZe0y/FucSuperX/actions/workflows/build.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

OriginOS 7 的 LSPosed 模块，用于自定义原子岛、系统液态玻璃、通知中心和状态栏。

> [!WARNING]
> 只适配 OriginOS 7。在其他系统或版本上大概率无效，甚至可能导致系统界面异常。

## 功能

- **原子岛**：纯黑底液态玻璃（透明度调节、上黑下透分层、莫奈取色光晕、无重启热切换）、胶囊左伸、开放实况通知白名单、普通通知上岛（支持自定义优先级）
- **系统液态玻璃**：调节控制中心、通知中心与通知的玻璃材质和背景模糊，关闭下拉背景缩放；可选调节智慧桌面与连接中心的原生玻璃
- **负一屏**：单独调节滑动过渡与背景层模糊，具体效果取决于桌面和智慧桌面版本
- **桌面**：调节 Dock 底色、材质不透明度与模糊强度；调节小组件背景板及近白、近黑文字颜色（不含图片内文字和独立自绘内容）
- **多任务**　可隐藏底部清除栏，调整任务卡片和缩略图圆角（0–80 dp）。隐藏清除栏和自定义圆角均默认关闭，启用后圆角半径默认为 34 dp。这些设置仅保存在本机。
- **通知中心**　支持居中大号时钟、自定义时钟字体、农历、横屏分栏、替换背景和上滑顶部模糊。竖屏下可独立开启「日期单行」，将日期和星期显示在同一行。
- **状态栏**：右侧显示网速（支持切换自定义单行或系统原生双行）、电池温度和电量信号圆环，可选把时间移到右侧及底部玻璃胶囊
  - [状态栏防烧屏](https://github.com/LuZe0y/FucSuperX/blob/v4.5.0/docs/OriginOS-17.0.10-burn-in.md)独立于图标自定义，默认对全部应用开启。在支持该机制的 AMOLED 设备上，可选择将系统亮屏位移扩展至全部或指定应用。未选应用沿用系统默认策略，开关和名单仅保存在本机。
  - [iOS 样式](#ios-style)：单卡或双卡圆角信号、扇形 Wi-Fi、大号制式、横向电池和左侧时钟设置
  - 「自定义」可选择圆润、小米风格、VIVO 四格 Wi-Fi。可将自绘图标与左侧系统图标的间距调至 −12 至 12 dp，默认 −4 dp。锚定中轴时优先对齐原生图标的可见内容。
  - 图标大小 10–35 dp，自定义电量衰减方向、槽位大小、胶囊上沿图标及圆润度；可选将 VPN 状态合并到主 Wi-Fi 或移动数据制式图标
  - 双卡信号堆叠：原生状态栏将双卡信号上下合并为一个图标，仅使用移动数据时在右侧显示制式标（支持隐藏、换字体和调大小，原子岛挤压时自动隐藏制式标并保留信号格），自动隐藏上下箭头
- **系统升级**：可选屏蔽系统更新检查与红点提醒（默认关闭）
- **设置与抄作业**：在系统「设置」首页顶部加入入口，支持中英切换、一键重启 SystemUI，以及通过分享码导入导出参数

分享码和参数备份现已包含 Dock、小组件颜色、应用列表、背景来源和双卡堆叠等设置。图片文件仍留在本机。状态栏编号 b1–b59 保持不变，新增项使用 b60–b67。可识别的贡献者分支旧码会自动转换。仅含 b40=1 时按 iOS 的信号与 Wi-Fi 间距处理。

## 要求与安装

需要 OriginOS 7，已 root 并安装支持 libxposed API 101+ 的 LSPosed。

1. 从 [Releases](https://github.com/LuZe0y/FucSuperX/releases) 下载 `FucSuperX-版本号.apk` 并安装（开发版在 [Actions](https://github.com/LuZe0y/FucSuperX/actions) 构建产物里）
2. 在 LSPosed 中启用模块，勾选作用域：
   - `com.android.systemui`（系统界面）
   - `com.vivo.systemuiplugin`
   - `com.android.settings`（设置）
   - `system`（系统框架，仅开放实况通知白名单需要）
   - `com.bbk.updater`（系统升级，仅屏蔽系统更新需要）
   - `com.bbk.launcher2`（多任务、Dock、小组件及负一屏滑动过渡）
   - `com.vivo.hiboard`（负一屏背景与应用材质）
   - `com.vivo.connbase.connectcenter`（连接中心应用材质）
3. 重启或软重启手机，从系统「设置」顶部入口或 LSPosed 模块设置打开配置

> [!NOTE]
> 为进驻 LSPosed 官方仓库，模块包名已改为 `io.github.luze0y.fucsuperx`。旧版（`io.luze0y.islandglass`）用户安装新版后请卸载旧版，卸载前可用「抄作业」导出参数。

<a id="ios-style"></a>
## iOS 状态栏样式（实验）

在「状态栏 → 启用状态栏自定义 → 图标与样式 → 图标样式」选择 **iOS**。沿用 FucSuperX 的 SystemUI 作用域。首次安装或更新模块后需重启系统界面或手机，后续可直接切换样式。原有四种样式及默认选择保持不变。无需同时启用 iOS-Signal。

- **显示**　按物理卡槽顺序绘制，上排为第一张卡，下排为第二张卡。无卡或无服务显示浅色点。iOS 样式与经典双卡堆叠优先显示系统默认数据卡的制式。VPN 和临时副卡路由不会覆盖有效的默认卡。切卡后清空旧制式，等待新卡上报。Wi-Fi 与制式共用宽度，切网时最多短暂保留空位。可选漫游 R、电量数字、内外闪电和额外读数。打开「合并 VPN 显示」后，Wi-Fi 使用钥匙角标，移动制式使用蓝色。没有绘制替代标记时保留原生 VPN 槽。
- **系统精简模式**　支持原生堆叠的机型上，模块沿用系统的双卡信号，按需应用「隐藏网络制式」、字体和大小。关闭模块堆叠后恢复系统当前选择的样式。自定义状态栏接管的区域只绘制一组信号。详见[新版兼容性说明](https://github.com/LuZe0y/FucSuperX/blob/v4.5.0/docs/OriginOS-17.0.10-signal.md)。
- **电池样式**　在「显示 → 电池样式」选择「经典」或「iOS 26」。经典为默认样式。iOS 26 使用细描边和独立圆角电芯，默认隐藏数字。两种样式分别记忆「电量数字」的选择。可隐藏数字、在电池内反色显示，或在电池右侧跟随状态栏前景色显示。右侧数字按位数预留空间。充电闪电位置、按电量着色和电池大小沿用原设置。
- **充电闪电**　开启「电池内显示闪电」后，数字隐藏或显示在电池右侧时，充电图标中央会出现带透明留白的大闪电。数字位于电池内时，数字旁显示小闪电。开启「按电量着色」可让充电中的电芯显示绿色。
- **大小和间距**　整体大小默认 90%，单项大小默认 100%，实际比例为两者相乘。信号、Wi-Fi、制式、电池分别缩放，间距随相邻图标大小调整，可按 0.1 dp 微调。为减少切网跳动，两种网络布局中较窄的一种会均分多出的空间。漫游 R 和外置闪电只在显示时占位。原子岛展开时先收起次要读数，再收紧间距，最后才隐藏网络槽并缩放信号与电池。
- **时钟**　保留系统左侧时钟并可调整字号、字重和偏移。可选显示一个状态图标，优先级为勿扰、静音、振动、闹钟。原生时钟末尾已有图标时不替换。打开「时间移至右侧」后改用原有读数设置。预览使用样例数据。
- **锁屏和还原**　「应用于锁屏状态栏」独立控制锁屏。自定义状态栏接管的区域不用再开原生双卡堆叠。关闭自定义和原生堆叠可以恢复系统图标。
- **分享与备份**　通过「抄作业」导入、导出或备份 iOS 样式参数。分享码中的 b18=5 对应 iOS 样式。

设计参考 [iOS-Signal](https://github.com/AieXile/iOS-Signal/tree/66d008ad799f76ad7aedae95c7aa3bcfeafbb045) 的状态栏交互。图形用 Canvas 独立绘制，文字使用本机字体。未引入 ColorOS 插件、字体文件、预设社区、手势导航或实验性应用返回功能。需要在具体 OriginOS 7 版本上检查切卡、切网、锁屏、原子岛、深浅色和停用恢复。

## 从源码构建

不使用 Gradle，`build.sh` 直接调用 R8、javac、d8、aapt2、zipalign 和 apksigner。

环境要求：JDK 17+、Android SDK（`build-tools;35.0.0`、`platforms;android-35`）、Python 3。

```bash
export ANDROID_HOME=~/android-sdk
./build.sh          # 输出 build/FucSuperX.apk
```

签名可通过环境变量指定：`KEYSTORE_PATH`（默认 `keystore.jks`，不存在时自动生成）、`KEYSTORE_PASSWORD`（默认 `android`）、`KEY_ALIAS`（默认 `land`）、`KEY_PASSWORD`（默认同 `KEYSTORE_PASSWORD`）。自编译签名与正式版不同，覆盖安装前需先卸载。

## CI

[`.github/workflows/build.yml`](.github/workflows/build.yml) 会在推送 `main` 或提交 PR 时构建测试包；推送 `v*` 标签时自动创建 Release 并同步到 LSPosed 官方仓库（`Xposed-Modules-Repo/io.github.luze0y.fucsuperx`），也支持在 Actions 手动触发补同步。

仓库 Actions Secrets：

| Secret | 用途 |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | base64 编码后的签名 keystore |
| `KEYSTORE_PASSWORD` | keystore 密码 |
| `KEY_ALIAS` | 密钥别名 |
| `KEY_PASSWORD` | 密钥密码 |
| `LSP_REPO_TOKEN` | 同步到 LSPosed 官方仓库的 PAT（未配置时跳过） |

未配置签名 Secrets 时会用临时密钥签名。

## 目录结构

```
src/        模块源码
stubs/      隐藏 API 编译期桩（不打进 APK）
res/        资源文件
xposed/     META-INF/xposed 配置
libs/       libxposed 与 DexKit 依赖
tools/      设备端调试脚本
docs/       架构说明
```

架构说明见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 贡献者

- [lhsjwz](https://github.com/lhsjwz)（[酷安主页](https://www.coolapk.com/u/21483657)）贡献了多任务卡片与清除栏、状态栏对齐与 Wi-Fi 样式、参数包扩展、自适应图标及回归测试，以及桌面 Dock、小组件、负一屏与应用液态玻璃等功能。
- 酷安：[@一二三四三伍陆染](https://www.coolapk.com/u/36563359)（[酷安主页](https://www.coolapk.com/u/36563359)）：17.0.9.51 实况通知白名单适配、Hook 安装健壮性与设置入口去重等修复

## 致谢

- [LSPosed](https://github.com/LSPosed/LSPosed)
- [libxposed](https://github.com/libxposed)
- [DexKit](https://github.com/LuckyPray/DexKit)
- [CombinedStatus v1.6.6](https://github.com/Aidenliuyu/Combinedstatus/releases/tag/v1.6.6) 为三款 Wi-Fi 图标提供了几何参数参考。

## 免责声明

本模块会修改系统界面进程，使用风险自负。因使用本模块造成的任何问题，作者不承担责任。

## 许可证

基于 [GPL-3.0](LICENSE) 开源。`libs/` 下的 libxposed 库遵循其各自的 Apache-2.0 许可证。
