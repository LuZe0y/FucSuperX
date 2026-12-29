package io.github.luze0y.fucsuperx;

import java.util.Map;

/** 主设置页（SettingsActivity）英文译文表（zh -> en）。 */
final class I18nMain {
    private I18nMain() {
    }

    static String singular(String key, String fallback) {
        return switch (key) {
            case "已选 %d 个应用" -> "%d app selected";
            case "%d 项参数" -> "%d setting";
            case "含 %d 项自定义改动，其余为默认" -> "%d setting changed. All others use their defaults.";
            case "已忽略 %d 项不兼容参数" -> "Skipped %d incompatible setting.";
            case "%d 条通知" -> "%d notification";
            default -> fallback;
        };
    }

    static void register(Map<String, String> m) {
        // 通用与导航
        m.put("返回", "Back");
        m.put("取消", "Cancel");
        m.put("保存", "Save");
        m.put("重试", "Retry");
        m.put("知道了", "OK");
        m.put("重启", "Restart");
        m.put("下一步", "Next");
        m.put("清除", "Clear");
        m.put("删除", "Delete");
        m.put("默认", "Default");
        m.put("自动", "Auto");
        m.put("倍数", "Multiplier");
        m.put("空", "Empty");
        m.put("保存失败：未连接 LSPosed 服务", "Save failed: LSPosed service disconnected");
        m.put("点按恢复默认值", "Tap to reset to default");

        // 语言切换
        m.put("语言", "Language");
        m.put("跟随系统", "Follow system");
        m.put("简体中文", "Simplified Chinese");

        // 首页
        m.put("功能", "Features");
        m.put("原子岛", "Island");
        m.put("液态玻璃、通知上岛与实况白名单", "Liquid glass, notifications & Live Updates");
        m.put("系统液态玻璃", "System Liquid Glass");
        m.put("通知、控制中心与锁屏材质", "Notifications, Control Center & Lock Screen");
        m.put("通知中心", "Notification Center");
        m.put("背景、大号时钟、文字玻璃与横屏", "Background, large clock, text glass & landscape");
        m.put("应用液态玻璃", "App Liquid Glass");
        m.put("负一屏与连接中心", "HiBoard & Connection Center");
        m.put("调节这两个应用的原生玻璃材质；负一屏整屏模糊单独设置",
                "Adjust native glass in these apps; HiBoard scene blur is separate");
        m.put("负一屏背景模糊", "HiBoard Background Blur");
        m.put("包括滑动过渡背景与负一屏背景模糊层", "Includes swipe transition and HiBoard blur layer");
        m.put("状态栏", "Status Bar");
        m.put("图标样式、读数、玻璃背景与防烧屏", "Icons, readouts, glass & burn-in protection");
        m.put("多任务", "Recents");
        m.put("卡片圆角与清除栏", "Card corners & Clear All bar");
        m.put("任务卡片", "Task Cards");
        m.put("自定义圆角", "Custom Corners");
        m.put("同时调整任务卡片和应用缩略图", "Applies to both task cards and app thumbnails");
        m.put("圆角半径", "Corner Radius");
        m.put("0–%d dp，点按数值恢复 %d dp", "0–%d dp. Tap the value to reset to %d dp.");
        m.put("底部操作", "Bottom Actions");
        m.put("隐藏清除栏", "Hide Clear All Bar");
        m.put("修改即时生效，仅保存在本机。", "Changes apply immediately and stay on this device.");
        m.put("抄作业", "Presets");
        m.put("分享码导入导出与本地备份", "Share codes & local backups");

        m.put("系统", "System");
        m.put("禁止检查更新", "Block System Updates");
        m.put("拦截系统更新检测与红点，升级前请先关闭", "Blocks update checks & badges; turn off before updating");
        m.put("设置首页入口", "Settings Home Entry");
        m.put("在系统设置顶部显示入口", "Show FucSuperX at the top of System Settings");
        m.put("重启系统界面", "Restart SystemUI");
        m.put("模块更新后需重启一次生效（需要 root）", "Required once after module update (root)");
        m.put("参数修改即时生效，无需 root（重启系统界面除外）。",
                "Changes take effect immediately without root (except Restart SystemUI).");
        m.put("状态栏与通知中心将短暂重载，不影响正在运行的通话和应用。",
                "Status bar and Notification Center will reload briefly. Active calls and apps are unaffected.");
        m.put("未找到系统界面进程", "SystemUI process not found");
        m.put("等待 root 命令超时，未能确认授权结果，请重试。",
                "The root command timed out; authorization status is unknown. Try again.");
        m.put("无法启动 su，请确认 root 管理器已安装。", "Unable to start su. Check that a root manager is installed.");
        m.put("等待 root 命令时被中断，未能确认重启结果。", "Waiting for the root command was interrupted; the restart result is unknown.");
        m.put("系统界面重启命令失败（退出码 %d），请在 root 管理器中检查授权。",
                "SystemUI restart command failed (exit code %d). Check authorization in your root manager.");
        m.put("需要 root 权限", "Root Access Required");
        m.put("请在 root 管理器中为 FucSuperX 授予超级用户权限后重试。",
                "Grant superuser permission to FucSuperX in your root manager and try again.");

        // 原子岛
        m.put("总开关", "Master Switch");
        m.put("启用液态玻璃", "Enable Liquid Glass");
        m.put("原生黑底半透液态玻璃，即时生效", "Native dark translucent liquid glass; applies immediately");
        m.put("底色透明度", "Background Transparency");
        m.put("越大越通透，0% 为纯黑", "Higher is clearer; 0% is solid black");
        m.put("过透可能影响浅色背景可读性，可在精细调节中开启自动反相",
                "High transparency may reduce readability on light backgrounds; enable Auto Invert in Fine Tuning");
        m.put("胶囊与大卡分层", "Pill & Card Layering");
        m.put("小胶囊深黑沉稳，大卡上黑下透配底部凝光", "Deep black pills; dark-to-clear cards with bottom glow");
        m.put("莫奈取色光晕", "Monet Color Glow");
        m.put("随专辑封面与应用图标叠加氛围光晕与彩边", "Tint glow and edges from album art and app icons");
        m.put("精细调节", "Fine Tuning");
        m.put("折射、高光、刷新率与自动反相", "Refraction, highlight, refresh rate & auto invert");
        m.put("材质刷新率", "Material Refresh Rate");
        m.put("动画撕裂时可固定为屏幕刷新率", "Lock to screen refresh rate if animations tear");
        m.put("模糊半径", "Blur Radius");
        m.put("0 为关闭", "0 to disable");
        m.put("折射强度", "Refraction Strength");
        m.put("折射范围", "Refraction Range");
        m.put("亮背景自动反相", "Auto Invert on Light Backgrounds");
        m.put("高透明度下白底页面自动反色文字", "Invert text over light pages at high transparency");
        m.put("胶囊布局", "Capsule Layout");
        m.put("胶囊向左伸展", "Shift Capsule Left");
        m.put("避免与状态栏右侧内容挤压", "Avoid crowding right-side status bar items");
        m.put("跟随右侧时间", "Follow Clock");
        m.put("始终左伸", "Always");
        m.put("关闭", "Off");
        m.put("排障", "Troubleshooting");
        m.put("诊断日志", "Diagnostic Logs");
        m.put("输出调试日志，排障时开启", "Output debug logs for troubleshooting");
        m.put("点按滑块右侧数值可恢复默认，修改即时生效。",
                "Tap the value pill on a slider to reset. Changes apply immediately.");

        // 通用材质词条（系统液态玻璃等共用）
        m.put("材质强度", "Material Intensity");
        m.put("高级参数", "Advanced");

        // 原子岛实况通知白名单
        m.put("实况通知白名单", "Live Updates Whitelist");
        m.put("开放实况通知白名单", "Enable Live Updates Whitelist");
        m.put("放行 Android 16 实况通知上岛，需在 LSPosed 勾选「系统框架」并重启",
                "Allow Android 16 Live Updates on Island; enable System Framework in LSPosed and reboot");
        m.put("放行范围", "Scope");
        m.put("全部应用", "All Apps");
        m.put("指定应用", "Selected Apps");
        m.put("应用列表", "App List");
        m.put("查看已适配应用并前往授权", "View supported apps & grant access");
        m.put("已选 %d 个应用", "%d apps selected");
        m.put("需在对应应用的「应用通知管理」开启「显示实时活动」才会真正上岛；仅支持适配了 Android 16 实况通知的应用。",
                "Enable \"Show live activities\" in each app's notification settings to show on Island. Only apps supporting Android 16 Live Updates work.");
        m.put("已添加系统框架作用域，重启手机后生效", "System Framework scope added; reboot to apply");
        m.put("请在 LSPosed 中勾选系统框架（%s）后重启手机", "Enable System Framework (%s) in LSPosed and reboot");
        m.put("搜索应用名或包名", "Search by app name or package");
        m.put("清除搜索", "Clear search");
        m.put("正在扫描已安装应用…", "Scanning installed apps…");
        m.put("未找到匹配的应用", "No matching apps found");
        m.put("已适配实况通知（%d）", "Live Updates Supported (%d)");
        m.put("未检测到声明实况通知权限的应用", "No apps declaring Live Updates permission found");
        m.put("其他应用（%d）", "Other Apps (%d)");
        m.put("展开其他应用", "Show Other Apps");
        m.put("收起其他应用", "Hide Other Apps");
        m.put("展开", "Expand");
        m.put("收起", "Collapse");
        m.put("已选 %d 个 · 点击折叠", "%d selected · Tap to collapse");
        m.put("已选 %d 个 · 点击展开", "%d selected · Tap to expand");
        m.put("点击折叠列表", "Tap to collapse list");
        m.put("未声明实况通知权限，点击展开", "Without Live Updates permission; tap to expand");
        m.put("通知设置", "Settings");
        m.put("无法打开应用通知设置", "Unable to open app notification settings");
        m.put("当前为「全部应用」模式，点按应用或「通知设置」即可前往系统开启「显示实时活动」。",
                "All Apps mode active. Tap an app or \"Settings\" to enable \"Show live activities\".");
        m.put("开启开关后即时生效；需在对应应用的「通知设置」中开启「显示实时活动」才会真正上岛。",
                "Changes apply immediately. Enable \"Show live activities\" in each app's Settings to show on Island.");

        // 原子岛普通通知上岛
        m.put("普通通知上岛", "Notifications on Island");
        m.put("将普通消息通知以胶囊送上原子岛", "Show regular notifications as Island pills");
        m.put("生效应用", "App Scope");
        m.put("选择应用", "Select Apps");
        m.put("未选择应用", "No apps selected");
        m.put("%d 条通知", "%d notifications");
        m.put("还有 %d 条", "+%d more");
        m.put("自动收回", "Auto Collapse");
        m.put("超时后自动收起胶囊，关闭则常驻直到通知清除",
                "Collapse the pill after the set time. When off, it stays until you dismiss the notification.");
        m.put("停留时长", "Display Duration");
        m.put("通知优先级", "Notification Priority");
        m.put("高于实况", "Above Live Updates");
        m.put("与实况同级", "Same as Live Updates");
        m.put("低于实况", "Below Live Updates");
        m.put("最低", "Lowest");
        m.put("普通通知占主胶囊，实况退居副胶囊",
                "Notifications use the main pill. Live Updates move to the secondary pill.");
        m.put("与实况同级，按最新到达抢占主胶囊",
                "Notifications and Live Updates have equal priority. The latest uses the main pill.");
        m.put("实况稳居主胶囊，普通通知居副胶囊",
                "Live Updates keep the main pill. Notifications use the secondary pill.");
        m.put("低于实况与音乐，不抢占媒体播放",
                "Below Live Updates and media playback");
        m.put("点击展开大卡", "Expand Card on Tap");
        m.put("点击胶囊展开通知详情，关闭则直接打开应用",
                "Tap pill to expand details; opens app directly when off");
        m.put("替代悬浮通知", "Replace Floating Notifications");
        m.put("上岛时隐藏系统悬浮通知，避免重复弹窗",
                "Hide system floating notifications to avoid duplicate popups");
        m.put("锁屏显示", "Show on Lock Screen");
        m.put("允许普通通知在锁屏状态上岛", "Allow regular notifications on Island when locked");
        m.put("自动排除常驻与实况通知，默认不抢占导航、通话或外卖等实况活动；实时生效无需重启。",
                "Automatically excludes ongoing and live notifications; does not interrupt navigation, calls, or deliveries by default. Takes effect immediately.");
        m.put("应用列表（%d）", "Apps (%d)");
        m.put("未找到可用的应用", "No available apps found");
        m.put("勾选后即时生效；仅在「指定应用」模式下生效，自动排除常驻与实况通知。",
                "Changes apply immediately. Used in Selected Apps mode only; ongoing and live notifications are automatically excluded.");

        // 系统液态玻璃
        m.put("调节系统液态玻璃", "Enable System Glass");
        m.put("按倍数调节系统玻璃与背景模糊，不含原子岛", "Scale glass and backdrop blur (excludes Island)");
        m.put("排除其他系统弹窗", "Exclude Other System Popups");
        m.put("指纹弹窗、小窗与分屏菜单等保持原样", "Keep biometric, floating window & split-screen popups stock");
        m.put("深色玻璃", "Dark Glass");
        m.put("通知中心深色玻璃", "Notification Center Dark Glass");
        m.put("控制中心深色玻璃", "Control Center Dark Glass");
        m.put("深色深浅（%）", "Dark Tint Depth (%)");
        m.put("共用于已开启的面板", "Shared across enabled panels");
        m.put("液态玻璃材质", "Liquid Glass Material");
        m.put("染色浓度，越小越通透", "Tint opacity multiplier; lower is clearer");
        m.put("饱和度", "Saturation");
        m.put("整体不透明度", "Overall Opacity");
        m.put("倍数，1.00 为原值", "Multiplier (1.00 = stock)");
        m.put("样式 0（控制中心等）", "Style 0 (Control Center, etc.)");
        m.put("染色浓度倍数", "Tint opacity multiplier");
        m.put("边缘高光强度", "Edge Highlight Intensity");
        m.put("边缘高光宽度", "Edge Highlight Width");
        m.put("下拉背景", "Panel Backdrop");
        m.put("背景模糊刷新率", "Backdrop Blur FPS");
        m.put("下次完全展开面板时生效", "Takes effect on next full panel expansion");
        m.put("系统默认", "System Default");
        m.put("跟随背景", "Follow Backdrop");
        m.put("跟随屏幕", "Follow Display");
        m.put("关闭背景缩放", "Disable Background Scaling");
        m.put("下拉面板时背景保持 1:1，消除四周镜像收缩",
                "Keep 1:1 panel background without mirrored edge shrink");
        m.put("背景模糊", "Backdrop Blur");
        m.put("全屏模糊倍数（最低 0.05，为 0 会导致系统界面崩溃）",
                "Fullscreen blur multiplier (min 0.05; 0 crashes SystemUI)");
        m.put("倍数 1.00 为系统原值；点按滑块右侧数值可恢复默认。原子岛不受本页影响。",
                "1.00 = stock value. Tap any value pill to reset. Does not affect Island.");

        // 通知中心
        m.put("背景", "Background");
        m.put("桌面壁纸", "Home Wallpaper");
        m.put("自选图片", "Custom Image");
        m.put("背景来源", "Background Source");
        m.put("横屏仍使用系统默认", "Landscape always uses system default");
        m.put("同步到控制中心", "Sync to Control Center");
        m.put("竖屏沿用相同背景", "Use the same background in portrait");
        m.put("动态壁纸取最近一次桌面画面，返回桌面后自动刷新。",
                "Live wallpapers use the latest home frame and refresh when you return home.");
        m.put("更换图片", "Change Image");
        m.put("居中裁切铺满", "Center-cropped to fill");
        m.put("清除自选图片", "Clear Custom Image");
        m.put("恢复系统默认", "Restore system default");
        m.put("找不到系统图片选择器", "System image picker not found");
        m.put("无法保存图片，请重试", "Failed to save image, please retry");

        m.put("时间与日期", "Clock & Date");
        m.put("大号居中", "Large Centered Clock");
        m.put("日期在上、大号时间在下居中显示", "Date on top, large clock centered below");
        m.put("日期单行", "Single-Line Date");
        m.put("日期与星期合并为一行", "Show date and weekday on one line");
        m.put("显示农历", "Show Lunar Date");
        m.put("在公历日期后附加农历", "Show the lunar month and day after the Gregorian date");
        m.put("农历%d月%d日", "Lunar %d/%d");
        m.put("农历闰%d月%d日", "Lunar %d/%d (leap month)");
        m.put("时间字号", "Clock Size");
        m.put("倍数，超宽时自动缩小", "Multiplier; auto-shrinks if too wide");
        m.put("下移距离", "Top Offset");
        m.put("竖屏整体下移，单位 dp", "Vertical shift in portrait (dp)");
        m.put("时钟与通知间距", "Clock-to-Notification Gap");
        m.put("竖屏大号居中生效，单位 dp，0 为默认", "Portrait large clock only (dp, 0 = default)");

        m.put("上滑顶部模糊", "Scroll Top Blur");
        m.put("延长顶部模糊", "Extend Top Blur");
        m.put("上滑通知时模糊延伸至时间下方，避免重叠", "Extends blur below clock when scrolling notifications");
        m.put("模糊延伸", "Blur Extension");
        m.put("时间下方额外延伸距离，单位 dp", "Extra distance below clock (dp)");
        m.put("模糊渐入", "Blur Fade-In");
        m.put("上滑渐现距离，单位 dp，0 为立即显示", "Scroll fade distance (dp, 0 = instant)");

        m.put("字体", "Font");
        m.put("时间字体", "Clock Font");
        m.put("跟随锁屏时同步锁屏字体", "Choose Lock Screen to match its clock font");
        m.put("跟随锁屏", "Lock Screen");
        m.put("时钟 常规", "Clock Regular");
        m.put("时钟 粗体", "Clock Bold");
        m.put("时钟 细体", "Clock Light");
        m.put("HA 衬线", "HA Serif");
        m.put("HA 方形", "HA Square");
        m.put("圆体", "Rounded");
        m.put("衬线", "Serif");
        m.put("粗衬线", "Slab");
        m.put("镂空", "Stencil");
        m.put("内线", "Inline");
        m.put("丝线", "Silk");
        m.put("窄体", "Condensed");
        m.put("紧凑", "Compressed");
        m.put("字重", "Font Weight");
        m.put("仅自选字体生效", "Applies to custom fonts only");

        m.put("文字玻璃材质", "Text Glass Material");
        m.put("启用文字玻璃", "Enable Text Glass");
        m.put("在时间与日期笔画内渲染玻璃，时钟改为原位淡入淡出", "Renders glass inside glyphs; clock fades in place");
        m.put("基础", "Basic");
        m.put("染色强度", "Tint Strength");
        m.put("折射", "Refraction");
        m.put("边缘高光", "Edge Highlight");

        m.put("横屏", "Landscape");
        m.put("横屏分栏", "Split Columns");
        m.put("时间日期与通知左右分栏", "Place clock/date and notifications side by side");
        m.put("时间日期位置", "Clock & Date Side");
        m.put("通知显示在另一侧", "Notifications appear on the opposite side");
        m.put("左半屏", "Left");
        m.put("右半屏", "Right");
        m.put("点按滑块右侧数值可恢复默认。", "Tap the value pill on a slider to reset to default.");

        // 作用域与未激活引导
        m.put("已添加系统升级作用域，重启手机后生效", "System Updater scope added; reboot to apply");
        m.put("请在 LSPosed 中勾选系统升级（%s）后重启手机", "Enable System Updater (%s) in LSPosed and reboot");
        m.put("模块未激活", "Module Inactive");
        m.put("未连接 LSPosed 服务", "LSPosed Service Disconnected");
        m.put("配置通过 LSPosed 模块通道同步，请按以下步骤激活",
                "Settings sync via LSPosed. Follow the steps below to activate.");
        m.put("1. 启用模块", "1. Enable Module");
        m.put("在 LSPosed 管理器中启用 FucSuperX", "Enable FucSuperX in LSPosed Manager");
        m.put("2. 勾选作用域", "2. Select Scope");
        m.put("系统界面 com.android.systemui、com.vivo.systemuiplugin、设置 com.android.settings；使用「禁止检查更新」时再勾选系统升级 com.bbk.updater",
                "Select com.android.systemui, com.vivo.systemuiplugin and com.android.settings. To block system updates, also select com.bbk.updater.");
        m.put("3. 软重启生效", "3. Soft Reboot");
        m.put("在 LSPosed 右上角执行软重启（或重启手机）后重新打开本页",
                "Run Soft Reboot in LSPosed (or reboot device) and reopen this page");
        m.put("已激活仍提示未连接：请确认 LSPosed 支持 libxposed API 101+ 且已重启生效。",
                "Still disconnected? Check that LSPosed supports libxposed API 101 or later and restart your phone.");

        // 抄作业 / 参数包 / 备份
        m.put("正在使用参数包", "Preset Active");
        m.put("本页可分享的功能开关与参数将存入参数包，点击管理",
                "Shareable settings on this page are saved to the active preset. Tap to manage it.");
        m.put("分享", "Share");
        m.put("导出参数包", "Export Preset");
        m.put("复制当前全部可分享功能参数的分享码", "Copy a share code for all shareable feature settings");
        m.put("导入参数包", "Import Preset");
        m.put("自动读取剪贴板，也可手动粘贴", "Read from the clipboard automatically or paste a code");
        m.put("当前参数包", "Active Preset");
        m.put("未导入", "None");
        m.put("已导入", "Imported");
        m.put("参数包状态", "Preset Status");
        m.put("尚未导入，可导入分享码或加载备份", "Import a share code or load a local backup");
        m.put("%d 项参数", "%d settings");
        m.put("当前包不含此分组", "Not included in this preset");
        m.put("清除参数包", "Clear Preset");
        m.put("移除参数包并关闭以上开关", "Remove the preset and turn off the switches above");
        m.put("本地备份", "Local Backups");
        m.put("备份当前参数", "Back Up Current Settings");
        m.put("保存当前生效参数到本地", "Save active settings locally");
        m.put("未设置", "Not Set");
        m.put("默认参数包", "Default Preset");
        m.put("关闭参数包时自动恢复为该备份", "Restored automatically when disabling a preset");
        m.put("已损坏", "Corrupted");
        m.put("开启参数包时，功能页修改仅存入参数包，不影响个人设置。关闭或清除后恢复为默认参数包（若已设置）或个人设置。备份仅存本机。",
                "While a preset is active, edits save to the preset without changing your personal settings. Disabling or clearing restores the default preset (if set) or your personal settings. Backups are stored locally.");
        m.put("包含各功能开关、Dock、小组件颜色与应用列表。多任务、防烧屏、中轴微调、语言、诊断、系统更新策略和设置入口保留本机设置。分享码和本地参数备份不含图片，自选背景使用本机已选图片。",
                "Presets include feature switches, Dock settings, widget colors and app lists. Recents, burn-in protection and its app list, alignment, language, diagnostics, update policy and the Settings shortcut stay on this device. Share codes and local backups use your local background image without including the file.");
        m.put("自选背景使用本机已选图片；此参数包不含图片，未选图片时使用系统默认。",
                "This preset uses the background image selected on this device. If none is selected, it uses the system background.");
        m.put("剪贴板不可用", "Clipboard unavailable");
        m.put("FucSuperX 参数包", "FucSuperX Preset");
        m.put("已复制分享码（全为默认参数）", "Share code copied (all defaults)");
        m.put("已复制分享码", "Share code copied");
        m.put("导出失败：%s", "Export failed: %s");
        m.put("粘贴「%s」开头的分享码", "Paste share code starting with \"%s\"");
        m.put("未在剪贴板检测到分享码，请手动粘贴", "No share code found in clipboard. Paste it below.");
        m.put("未找到以「%s」开头的分享码", "No share code starting with \"%s\" found");
        m.put("无效的分享码：%s", "Invalid share code: %s");
        m.put("全部为默认参数", "All values are default");
        m.put("含 %d 项自定义改动，其余为默认", "%d settings changed. All others use their defaults.");
        m.put("已忽略 %d 项不兼容参数", "Skipped %d incompatible settings.");
        m.put("「导入并使用」会替换当前参数包，「存为备份」仅保存不生效。",
                "\"Import & Apply\" replaces the active preset. \"Save as Backup\" stores a copy without applying it.");
        m.put("存为备份", "Save as Backup");
        m.put("导入并使用", "Import & Apply");
        m.put("导入的参数包", "Imported Preset");
        m.put("已启用「%s」", "Enabled \"%s\"");
        m.put("已恢复默认参数包「%s」", "Restored default preset \"%s\"");
        m.put("清除后将恢复为默认参数包「%s」（会覆盖个人设置），本地备份不受影响。",
                "Clearing restores default preset \"%s\" (overwriting personal settings). Backups are unaffected.");
        m.put("清除后将恢复为个人设置，本地备份不受影响。",
                "Clearing restores your personal settings. Backups are unaffected.");
        m.put("已清除参数包", "Preset pack cleared");
        m.put("备份失败", "Backup failed");
        m.put("已备份「%s」", "Saved backup \"%s\"");
        m.put("留空则用当前时间命名", "Leave blank to use current timestamp");
        m.put("加载并使用", "Load & Apply");
        m.put("复制分享码", "Copy Share Code");
        m.put("取消默认参数包", "Unset as Default");
        m.put("设为默认参数包", "Set as Default");
        m.put("重命名", "Rename");
        m.put("备份已损坏", "Backup is corrupted");
        m.put("已复制「%s」的分享码", "Copied share code for \"%s\"");
        m.put("已取消默认参数包", "Default preset cleared");
        m.put("已设为默认参数包", "Set as default preset");
        m.put("重命名失败", "Rename failed");
        m.put("删除备份", "Delete Backup");
        m.put("删除「%s」？删除后将不再有默认参数包。", "Delete \"%s\"? This will also clear your default preset.");
        m.put("删除「%s」？", "Delete \"%s\"?");
        m.put("已删除", "Deleted");
        m.put("还没有备份", "No backups yet");
        m.put("不设置", "None");

        // 关于与更新
        m.put("关于", "About");
        m.put("陈破孩", "陈破孩");
        m.put("作者", "Author");
        m.put("酷安 · coolapk.com/u/%s", "CoolApk · coolapk.com/u/%s");
        m.put("GitHub 仓库", "GitHub Repository");
        m.put("检查中…", "Checking…");
        m.put("检查更新", "Check for Updates");
        m.put("检查新版本并镜像下载", "Check for a new version and download it from a mirror");
        m.put("自动检查更新", "Check for Updates Automatically");
        m.put("进入主页时静默检查，每 6 小时最多一次", "Check silently when you open the home page, at most once every 6 hours.");
        m.put("没有可用的浏览器", "No browser available");
        m.put("返回内容无效", "Invalid response");
        m.put("连接超时", "Connection timed out");
        m.put("检查更新失败：%s", "Update check failed: %s");
        m.put("已是最新版本 %s", "Already up to date (%s)");
        m.put("发现新版本 %s", "New Version %s");
        m.put("当前版本 %s", "Current version: %s");
        m.put("浏览器打开", "Open in Browser");
        m.put("下载并安装", "Download & Install");
        m.put("下载 %s", "Downloading %s");
        m.put("连接中…", "Connecting…");
        m.put("没有可用节点", "No mirror available");
        m.put("%s：%s", "%s: %s");
        m.put("下载失败，%s", "Download failed: %s");
        m.put("已取消", "Cancelled");
        m.put("节点 %s", "Mirror: %s");
        m.put("文件不完整", "Incomplete file");
        m.put("安装包无效", "Invalid APK package");
        m.put("安装失败：%s", "Install failed: %s");
        m.put("无法打开系统安装确认页", "Unable to open system installer");
        m.put("更新完成", "Update complete");
        m.put("安装失败：签名与当前版本不一致，需先卸载",
                "Install failed: signature mismatch, uninstall existing app first");
    }
}
