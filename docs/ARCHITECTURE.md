# FucSuperX 架构说明（v4.5.0）

包名 `io.github.luze0y.fucsuperx`，LSPosed 模块（libxposed API 102，`minApiVersion=101`），仅适配 OriginOS 7。源码位于 `src/io/github/luze0y/fucsuperx/`（45 个 Java 文件）。

## 1. 总览：进程、作用域与入口分发

```mermaid
flowchart LR
    subgraph APK["FucSuperX.apk"]
        ME["ModuleEntry<br/>(约 320 行纯路由入口)"]
        CF["Conf / Pack / I18n"]
        UI["SettingsActivity + 子页面<br/>IslandPage / StatusBarPage<br/>IslandAppPickerPage 子类"]
        XP["XposedProvider<br/>(libxposed-service)"]
        META["META-INF/xposed<br/>module.prop / java_init.list / scope.list"]
    end

    LSP["LSPosed 框架<br/>远程偏好 group=config"]

    subgraph P0["system (system_server)"]
        SS["绝对隔离：仅 Conf + IslandWhitelist"]
    end
    subgraph P1["com.android.systemui"]
        SYS["SystemGlass / PanelBlurFps / PanelDarkGlass<br/>NcLand / NcTopBlur / NcSpacing / NcBackground<br/>SbCapsule / SbSignalStack<br/>插件 CL → SystemGlass 背景模糊 / IslandWhitelist / IslandNoticePoster / NcHeader"]
    end
    subgraph P2["com.vivo.systemuiplugin"]
        PLG["主进程：SystemGlass + IslandWhitelist(设置项)<br/>:island 进程：IslandGlass / IslandLeftShift / IslandWhitelist / IslandNoticeRenderer"]
    end
    subgraph P3["com.android.settings"]
        SET["SettingsHook（首页顶部入口）"]
    end
    subgraph P4["com.bbk.updater"]
        UPD["UpdaterHook（DexKit 屏蔽更新检查）"]
    end
    subgraph P5["com.bbk.launcher2"]
        LCH["LauncherRecents / LauncherDock / LauncherWidget<br/>LauncherWidgetText / HiboardGlass"]
    end
    subgraph P6["com.vivo.hiboard / com.vivo.connbase.connectcenter"]
        AG["SystemGlass（appGlassHost）<br/>HiboardGlass"]
    end

    META --> LSP
    LSP -- "java_init.list 加载" --> ME
    ME -- "onSystemServerStarting" --> SS
    ME -- "onPackageLoaded / onPackageReady" --> SYS
    ME -- "onPackageLoaded / onPackageReady" --> PLG
    ME -- "onPackageReady" --> SET
    ME -- "onPackageReady" --> UPD
    ME -- "onPackageReady" --> LCH
    ME -- "onModuleLoaded / onPackageReady" --> AG
    SET -- "launchIntent" --> UI
    XP -- "Binder" --> UI
    UI -- "getRemotePreferences 写" --> LSP
    LSP -- "getRemotePreferences 读 + 变更回调" --> CF
    CF --> ME
```

`ModuleEntry` 保持约 320 行纯路由逻辑，零 `android.view` / `android.widget` / `android.graphics` import，确保加载到 `system_server` 时绝对隔离，不触碰任何 UI 或图形类。

`xposed/scope.list` 声明 8 个作用域：

| 作用域 | 运行进程 | 挂载模块 | 说明 |
| --- | --- | --- | --- |
| `system` | `system_server` | `IslandWhitelist.installSystemServer` | 可选；仅开放实况通知白名单需要。`onModuleLoaded` 检测到 `systemServer` 后立即返回，只初始化 `Conf` 与 `IslandWhitelist` |
| `com.android.systemui` | `com.android.systemui` | `SystemGlass`、`PanelBlurFps`、`PanelDarkGlass`、`NcLand`、`NcTopBlur`、`NcSpacing`、`NcBackground`、`SbCapsule`、`SbSignalStack`；并 Hook `BaseDexClassLoader` 捕获插件 `ClassLoader` 挂载 `SystemGlass` 插件背景模糊、`IslandWhitelist`、`IslandNoticePoster`、`NcHeader` | 核心宿主进程 |
| `com.vivo.systemuiplugin` | `com.vivo.systemuiplugin` / `:island` | 主进程：`SystemGlass`（含插件 APK 背景模糊）、`IslandWhitelist.installSettings`；`:island` 进程：`IslandGlass`、`IslandLeftShift`、`IslandWhitelist.installPlugin`、`IslandNoticeRenderer` | 原子岛与通知管理设置页所在插件 |
| `com.android.settings` | `com.android.settings` | `SettingsHook` | 在系统「设置」首页顶部插入 FucSuperX 入口 |
| `com.bbk.updater` | `com.bbk.updater` | `UpdaterHook` | 可选；屏蔽系统自动/手动更新检查与红点 |
| `com.bbk.launcher2` | `com.bbk.launcher2` 主进程 | `LauncherRecents`、`LauncherDock`、`LauncherWidget`（含 `LauncherWidgetText`）、`HiboardGlass.installLauncher` | 多任务卡片与清除栏、Dock 材质、小组件背景与文字颜色、负一屏滑动过渡模糊 |
| `com.vivo.hiboard` | `com.vivo.hiboard` 主进程 | `SystemGlass`（`appGlassHost`）、`HiboardGlass.installHiboard` | 负一屏应用材质与背景模糊层 |
| `com.vivo.connbase.connectcenter` | `com.vivo.connbase.connectcenter` 主进程 | `SystemGlass`（`appGlassHost`） | 连接中心原生玻璃材质 |

## 2. 配置通路、抄作业与设置界面

```mermaid
flowchart TB
    UI["SettingsActivity & 子页面<br/>OS7 风格卡片 / 滑块 / 开关<br/>I18n (zh / en)"] -->|"XposedService 远程偏好（唯一通道）"| RP["config<br/>键名 = persist.land.* 去前缀"]
    UI -.->|"未激活 / 服务未连接"| IN["激活指引页"]
    RP --> G["Conf.get(prop, def)"]
    PK["Pack（抄作业参数包）<br/>魔数「咕嘎」· i/s/n/b 四组<br/>copy_{分组}=1 时优先读 pk_{键}"] --> G
    RP -->|"OnSharedPreferenceChange"| TH["Conf 分组节流（120ms 窗口）<br/>合并后通知分组内各配置域"]
    TH --> SUB["各模块 Conf.subscribe 无重启热生效"]
```

- **`Conf`**：各作用域进程统一通过 `Conf.get` 读取配置、通过 `Conf.subscribe` 订阅变更；对批量改键（如导入参数包）按分组做 120ms 节流合并。
- **`Pack`** 使用以 `咕嘎` 开头的增量分享码，仅写出偏离默认值的参数。`KEYS` 在各分组末尾追加编号，保留 `i1–i5` 空位。四组有效编号为 `i6–i30`、`s1–s28`、`n1–n24` 和 `b1–b67`。其中 `b35–b59` 属于 iOS 样式，`b60–b67` 用于胶囊间距、Wi-Fi 样式、功能开关和双卡堆叠。应用列表在分享码中以 `+` 分隔，显式空列表可覆盖个人设置。分组切换和批量变更通过 `Pack.triggers` 刷新关联订阅者。
- **界面与多语言**：
  - `SettingsActivity`：纯代码构建的 OriginOS 7 风格配置界面（含自定义 `Card` / `PressRow` / `Switch`、安全区 `GlassDialog`、内置检查更新与「抄作业」导入导出）。
  - 独立子页面与基类：
    - `IslandPage`：原子岛配置页，拆为四大平级卡片（液态玻璃材质、胶囊布局、普通通知上岛、实况通知白名单）及页底排障卡片；
    - `IslandAppPickerPage`：原子岛选应用子页公共基类，封装搜索栏、异步扫描、128 项图标缓存与生命周期管理；`IslandWhitelistPage`（实况通知白名单）与 `IslandNoticeAppsPage`（普通通知上岛应用）均继承自此类；
    - `StatusBarPage` 提供状态栏样式和原生双卡堆叠设置，预览与 SystemUI 共用绘制代码。
  - `I18n` / `I18nMain` / `I18nSub` + `res/values(-en)/strings.xml` 默认跟随系统语言，中文环境显示简体中文，其他环境显示英文。设置首页入口摘要、原子岛通知计数、农历和导入参数包的默认名称均跟随模块语言（`persist.land.ui_lang`）显示。

## 3. 原子岛子系统

### 3.1 液态玻璃材质（`IslandGlass`）

运行在 `com.vivo.systemuiplugin:island` 进程，统一管理原生液态玻璃管线、视觉分层与全状态热还原：

- **方案 3 原生纯黑底液态玻璃**：主容器与副胶囊统一走 `View.setMaterial(0, 2)` → `setMaterialFPS` → `setGlassEffectCustomized` → `setGlassEffectInnerStrokeLight` → 13 参 `setMaterialCustomized`（纯黑底色 `0xFF000000` + 线性底色透明度调节），替代旧版独立画笔拦截方案。
- **胶囊与大卡分层（`adaptive`）**：默认开启；小胶囊保持深黑融孔，展开大卡叠加「上黑下透」渐变遮罩与两层宽幅云雾底泛光（`VEIL` / `GLOW` / `CORE` 复用绘制对象，无每帧分配）。
- **莫奈取色光晕（`monet`）**：默认开启；通过 16×16 复用采样与 24 桶色相聚类提取专辑封面或通知图标主色，写入第二层染色遮罩、内边缘高光与底部泛光，带 280ms 平滑缓动。
- **全状态备份底层修复与无重启热还原**：按 `ContainerAnimatorCommon` 实例（`Holder` 状态机）备份全部改写状态，包括原背景画笔（透明覆盖与还原）、摄像头小圆点态回退纯黑、过渡动画保玻璃与逐帧主/副胶囊材质区域同步、音乐卡片 `#background_show` 原 `Drawable`、充电 `PAGView` 预乘去黑底（`UNBLACK_AGSL`）与原 `RenderEffect`、双层光效 alpha、外描边压制及双胶囊黏连桥补绘。关闭 `island_glass_on` 时直接无损热还原，不重启 `:island` 进程。
- **亮背景自动反相（`auto_invert`）**：收入「精细调节」且默认关闭（零常驻开销）；开启后按需注册 `CompositionSamplingListener`（通过 `stubs/` 编译）按迟滞亮度阈值反相浅色背景上的文字/控件，关闭即注销并还原 `layerType`。

### 3.2 胶囊左侧伸展（`IslandLeftShift`）

运行在 `com.vivo.systemuiplugin:island` 进程，独立于液态玻璃开关，支持三档模式（`auto` 跟随状态栏右侧时间 / `on` 始终左伸 / `off` 保持原生居中）：

- Hook `ContainerAnimatorCommon`、左右翼模板、布局边界及 `IslandNotifyHelper`，将主/副胶囊向摄像头左侧伸展并补齐 `TouchDelegate` 与状态栏避让偏移；
- 支持运行期热切换，关闭时立即还原右翼内边距、`translationX`、`TouchDelegate` 与居中 bounds。

### 3.3 开放实况通知白名单（`IslandWhitelist`）

通过不可变 `Snapshot` 无锁判定（`all` / `custom`），三处未混淆 Hook 协同放行 Android 16 实况通知（`POST_PROMOTED_NOTIFICATIONS`）：

1. `system_server`：`VivoNotificationManagerServiceImpl.isInLiveupdateWhiteList`
2. `SystemUI` / `:island` 插件：`LiveUpdateWhitelistHelper.isInWhitelist`
3. `com.vivo.systemuiplugin` 主进程：`VIvoNotificationSettingUtils.isInLiveUpdateWhitelist`（解锁「应用通知管理 → 显示实时活动」原生开关）

### 3.4 普通通知上原子岛（三层跨进程拆分）

拆分为配置/协议层、发送层与渲染层，隔离进程依赖：

- **`IslandNoticeConfig`**（共享层）：无 UI/Xposed 依赖，承载跨进程共享配置键、不可变 `Snapshot`、胶囊协议常量（固定合并 ID `fsx_noti_group`）与 JSON v2 编解码。
- **`IslandNoticePoster`**（`com.android.systemui` 插件 ClassLoader）：Hook `PluginNotificationListenerImpl.onNotificationPosted / onNotificationRemoved`，按规则过滤并维护多条活跃队列与自动收回定时器，组装 `IslandDataBean` 经 `IslandServiceProxy.postIslandDataBean` 推送/撤回；开启替代悬浮通知时 Hook `VivoSuperXNotificationPolicy.shouldHeadsUp` 返回 `-1`。前台拦截按 `(pkg, userId)` 精确区分主应用与应用分身，避免跨空间误判不上岛；支持 4 档通知优先级热切换。
- **`IslandNoticeRenderer`**（`com.vivo.systemuiplugin:island`）：Hook `IslandUtils.isClickable` / `AtomSideIslandTemplate` 放行点击展开；Hook `AtomMainIslandLeftTemplate` 渲染多条合并态「双图标叠层 + `(+N)` 药丸徽标」；在 `NewSuperXLoader.generateCardView` 中按 `businessFeature` JSON 构建透明底托原生详情大卡，经 `BigCardLoadUtils` 处理点击跳转。

## 4. 系统液态玻璃与通知中心子系统

### 4.1 系统液态玻璃（`SystemGlass` / `PanelBlurFps` / `PanelDarkGlass`）

- **`SystemGlass`**：作用于 `SystemUI` 与插件主进程（排除 `:island` 进程、音量面板、`SbCapsule` 自管背景及可选排除非通知栏/控制中心/锁屏弹窗）。拦截 `BlurMaterial.resolveGlassEffectBlurGeometryByStyle` 与 `VivoViewImpl.setMaterialCustomized`（10 / 13 / 14 参重载）缩放预设 `401~434` 及样式 `0` 参数，并记录 `setMaterialForce`（2 / 3 参重载）与自定义参数以实现无重启即时重放。下拉全屏背景模糊（`sysglass_bg_blur`）与背景缩放锁定 `1.0`（`sysglass_bg_no_scale`，默认开启，消除 `0.92x` 镜像收缩）同时 Hook `SystemUI` 与插件 `SystemUIPlugin` 两个 APK 的 `VivoDynamicBlurBg.setBlurRadius` / `setMaterialScale`（插件进程及其在 `SystemUI` 进程内动态加载的插件 `ClassLoader` 都安装），每类独立记录并重放；目标由 `SystemUiDex` 解析（固定类名直连优先，DexKit 按 setter 字符串/代理调用结构兜底并缓存）。在 `com.vivo.hiboard` / `com.vivo.connbase.connectcenter` 中以 `appGlassHost` 模式运行，需同时开启 `sysglass` 与 `sysglass_apps`（默认关闭）。
- **`SystemUiDex`（DexKit 目标解析）**：解析 `com.android.systemui` 与 `com.vivo.systemuiplugin` 两个 APK 中包名不同的 `VivoDynamicBlurBg`（类或私有 setter 改名时通过 DexKit `usingStrings` / `addInvoke` 定位并校验 `void(float)` 签名），结果按 `QUERY_VER + APK 路径/大小/修改时间` 缓存到对应 APK 设备加密目录；直连成功或命中缓存时不加载 `libdexkit.so`。
- **`HiboardGlass`**：`com.bbk.launcher2` 中仅在 `HiBoardBlurControllerImpl.onHiBoardProgressed` 调用内缩放 `TransitionBlurView.setClarity` 首参；`com.vivo.hiboard` 中仅对资源名 `hiboard_blur_view` 缩放 `View.setMaterialBlurRadius`，由 `hiboard_blur_percent`（0–100）独立控制。
- **`PanelBlurFps`**：Hook `VivoBlurRender` 帧率追踪器，控制通知/控制中心完全展开时的全局模糊录制帧率策略。
- **`PanelDarkGlass`**：独立为通知中心或控制中心玻璃材质叠加可调深度的深色染色层。

### 4.2 通知中心（`Nc*`）

| 类 | 所在 ClassLoader | 职责 |
| --- | --- | --- |
| `NcHeader` | SystemUI 插件 | 在 `VivoQSHeader` 测量前合并日期与星期，竖屏单行日期可独立于大号居中开关生效。支持农历、时钟字体、字重与下移偏移，配合文字玻璃处理头栏透明度 |
| `NcTextGlass` / `NcTextGlassShader` | SystemUI 插件 | 在时钟/日期笔画内渲染液态玻璃字形材质与平滑揭示过渡 |
| `NcTopBlur` | SystemUI 主进程 | 配合 `NcHeader` 延长 `top_blur_view` 及通知列表材质渐变高度，按上滑距离渐入 |
| `NcLand` | SystemUI 主进程 | 横屏分栏布局（左侧/右侧半屏时间日期 + 另一侧通知列表，按挖孔对称留白） |
| `NcSpacing` | SystemUI 主进程 | Hook `QuickSettingsControllerImpl.calculateNotificationsTopPadding` 调节通知列表顶部留白 |
| `NcBackground` / `NcBackgroundImage` / `NcGlassBackdrop` | SystemUI 主进程 | 通知中心自定义/壁纸底图替换（无暗灰遮罩、下拉深度缩放）；通过全分辨率异步 ping-pong 缓冲把静态底图送入原生玻璃合成器，平滑衔接通知中心 ↔ 控制中心双向横滑，避免模糊半径跳变与回退闪屏 |

## 5. 状态栏子系统

- `SbAlignment` 根据原生图标可见区域的中心中位数对齐内容与玻璃背景。`SbWifiGeometry` 定义三种 Wi-Fi 轮廓，`SbWifi` 缓存绘制路径。iOS 样式继续由 `IosIcons`、`IosLayout` 和 `IosClock` 负责。iOS 与经典双卡堆叠通过 `SbDataSim` 监听默认数据订阅，按物理卡槽排列信号，分别处理信号排序和制式归属。
- `SbSignalStack` 在每个状态栏容器中识别可见槽。经典模式合并两个不同订阅的 `mobile` 视图。精简模式保留 `vivo_stacked_mobile`，只在双实体卡时按需修改独立的 `vivo_simple_network_type`。切换或停用时还原图标。见[官方实现与验证范围](OriginOS-17.0.10-signal.md)。

- **状态栏液态玻璃胶囊（`SbCapsule` / `SbGlyph` / `SbReadouts`）**：
  - `SbBurnIn` 独立于图标自定义开关，按本机配置扩展当前 `PhoneStatusBarView` 实例的位移应用名单。自绘内容继承 `status_bar_contents` 的平移，玻璃背景单独同步。原子岛安全边界按系统轨迹最靠近岛的位置计算。见[亮屏状态栏防烧屏位移](OriginOS-17.0.10-burn-in.md)。
  - 挂载于 `PhoneStatusBarView`（及可选 `VivoKeyguardStatusBarView` 锁屏同步），将 `mobile` / `wifi` / `airplane`、新版精简模式的四个网络槽及按需接管的 `network_speed` 加入 `StatusIconContainer` 忽略槽位并隐藏原生电池（可选拦截 `Clock` 将时间移入右侧）。恢复时仅移除模块加入的槽位。
  - 自绘电量信号圆环（`SbGlyph`：圆环/三层环/双侧点/自定义）、网速与电池温度读数（`SbReadouts`）及独立液态玻璃背景；网速支持在自定义单行与系统原生双行样式间热切换。图标大小 10–35 dp，自定义样式支持电量衰减方向、槽位大小（50%–125%）、胶囊上沿槽与 R 角圆润度（0%–200%）；可选将 VPN 状态合并到主 Wi-Fi 或移动数据制式图标（无可用槽位时保留原生 VPN 图标）。
  - 当原子岛展开造成空间挤压时，按优先级渐进隐藏次要图标 → 温度 → 网速 → 右侧时间（单窄胶囊下保留网速 + 温度），确保电池圆环不缩水且不越界。
- **原生状态栏双卡信号堆叠（`SbSignalStack`）**：
  - 仅作用于顶栏与锁屏 `StatusIconContainer`（不触碰控制中心双行运营商信号）；当 `SbCapsule` 接管 `"mobile"` 槽位时自动跳过并完整还原，两者零冲突。
  - 保留卡 2 视图附着以持续接收 `MobileIconBinder` 更新，通过 Hook `ModernStatusBarView.isIconVisible()` 隐藏卡 2 槽位、复用原生容器排版与原子岛避让；在卡 1 宿主上绘制 `StackedSignalDrawable`（上排卡 1 四格竖条 + 下排卡 2 四颗圆角胶囊）。
  - 仅在纯移动数据活跃（非 Wi-Fi 且移动数据开启）时，在信号格右侧以 iOS 轻中等字重自绘 `NetworkTypeDrawable`（`5G`/`5GA`/`4G` 等），与堆叠信号格顶底双边齐平，同时支持隐藏制式标、切换字体与缩放大小（80%~120%），并在原子岛挤压状态栏时自动隐藏制式标、保留堆叠信号格；同时隐藏 `#inout_container` / `#mobile_in` / `#mobile_out` 上下数据箭头，退出堆叠时无损恢复。

## 6. 桌面与负一屏扩展

- `LauncherRecents` 在桌面主进程加载多任务插件时接入清除栏、任务卡片和缩略图。`RecentsDex` 负责备用入口解析，`RecentsConfig` 与 `RecentsRules` 管理本机配置及恢复规则。

- **`LauncherDock`（`com.bbk.launcher2` 主进程）**：Hook `NinePatchInsideBlurView` 的遮罩 alpha / 底色 alpha，以及 Material SDK builder 的整体不透明度与模糊系数；通过 `dock_on`、`dock_tint`、`dock_alpha`、`dock_blur` 热调节，重放时保留原始底色与材质不透明度。
- **`LauncherWidget` / `LauncherWidgetText` / `WidgetTextColor`**：识别 `AppWidgetHostView` 与 Launcher/QuickCard 宿主，仅缩放背景 Drawable 的 alpha（`widget_alpha`）；按近白（最小通道 ≥210）与近黑（最大通道 ≤65）阈值替换小组件文字颜色（`widget_text_on_dark` / `widget_text_on_light`，支持 `#RRGGBB` 与跟随系统），挂载、换色与关闭时尽量还原；睡眠、设备电量小组件允许调整 Ripple 背景 alpha。
- **`HiboardGlass`**：`com.bbk.launcher2` 中仅在 `onHiBoardProgressed` 调用内缩放过渡模糊首参；`com.vivo.hiboard` 中对资源名 `hiboard_blur_view` 缩放 `setMaterialBlurRadius`，由 `hiboard_blur_percent` 独立控制并缓存原始请求用于热更新。
- **`LauncherDex`（DexKit 目标解析）**：新增 Hook 内部目标（Dock `q(float)` / `setColor(int)`、Material SDK builder `b0(float)` 与目标 View 字段、`c9.d.x(View,float,boolean,float)` 的 `"setDockViewMaterialEffect"` 常量、`onHiBoardProgressed` / `setClarity`、`AppWidgetHostView` 子类与 `getAppWidgetInfo` 宿主）通过 DexKit 按结构特征唯一命中；结果与固定回退值按 `QUERY_VER + APK 路径/大小/修改时间` 序列化缓存到目标 APK 设备加密目录，命中缓存时不加载 `libdexkit.so`、不打开 DexKit。稳定未混淆的 framework API（`View` / `TextView` 生命周期与背景/文字颜色回调、`View.setMaterialBlurRadius`）仍按固定签名直接 Hook。
- **公共 DexKit 基础设施**：`DexKitSupport` 统一懒加载 `libdexkit.so`（`System.loadLibrary` 失败时按 `nativeLibraryDir/libdexkit.so`）及原子缓存文件读写；`UpdaterHook` 复用同一 native/缓存实现并保留其独立搜索特征。

## 7. 设置首页入口与系统升级屏蔽

- **`SettingsHook`（`com.android.settings`）**：Hook `dashboard.a` 构造在下标 0 插入单例 `Tile`（id `-0x46535558`），Hook `h0.B` 持有适配器支持开关实时增删，在 `h0$h` 绑定后绘制光学居中图标、标题与摘要，点击跳转 `SettingsActivity`。当前 ROM 的固定入口优先直连；`SettingsDex` 在直连失败时通过 DexKit 按 `Tile` 类型、`(List, List)` 适配器方法、6 参绑定方法与 `dashboard` 内部类/字段特征恢复目标并校验，避免 ROM 更新后设置入口静默失效。
- **`UpdaterHook`（`com.bbk.updater`）**：
  - 自动检查：Hook `UpdateCheckStrategy.startAutoCheck` 及开机/小时级闹钟注册（放行公测/内测页即时刷新）。
  - 联网检查：首次通过随 APK 解压的 `libdexkit.so`（`DexKitBridge`）按特征搜索混淆后的检查任务方法，并按系统升级 APK 的路径/大小/修改时间缓存至设备加密存储；开启屏蔽时直接返回 `retcode 210`（「已是最新版本」），由原版流程清除红点与旧缓存。

## 8. 构建与发布流水线

```mermaid
flowchart LR
    DK["0. 解包 dexkit-2.3.0.aar<br/>R8 按 dexkit.pro 裁剪依赖"] --> J1["1. javac stubs/<br/>(仅编译期 classpath)"]
    J1 --> J2["1. javac src/<br/>android.jar + libxposed + dexkit"]
    J2 --> D8["2. d8 --min-api 31<br/>单 classes.dex 校验"]
    R["3. aapt2 compile/link<br/>res + AndroidManifest.xml"] --> PK
    D8 --> PK["4. Python 打包<br/>classes.dex + libdexkit.so<br/>+ META-INF/xposed/*"]
    PK --> ZA["5. zipalign"] --> AS["6. apksigner"] --> OUT["build/FucSuperX.apk"]
```

- **本地构建（`build.sh`）**：无 Gradle，依赖 JDK 17+、Android SDK（`platforms;android-35`、`build-tools;35.0.0`）与 Python 3；强制单 `classes.dex`。
- **CI 与双仓发布（`.github/workflows/build.yml`）**：
  - `push main` / `pull_request`：自动构建并上传 `FucSuperX-版本号.apk` Artifact。
  - `push tags v*`：自动创建主仓 GitHub Release（从附注标签正文提取更新日志），随后执行 `Sync to LSPosed Repo`——使用 `LSP_REPO_TOKEN` 仅同步 `README.md`、`SUMMARY` 以及 `[versionCode]-[versionName]` Release + 正式签名 APK 至 `Xposed-Modules-Repo/io.github.luze0y.fucsuperx`（绝不推送源码；亦支持 `workflow_dispatch` 手动补同步）。
