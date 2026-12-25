package io.github.luze0y.fucsuperx;

import java.util.Map;

/** 状态栏子页与设置首页入口的英文译文表。 */
final class I18nSub {
    private I18nSub() {
    }

    static void register(Map<String, String> m) {
        // 设置首页入口
        put(m, "模块设置", "Module settings");

        // 总开关与底部提示
        put(m, "总开关", "Master");
        put(m, "启用状态栏自定义", "Custom status bar");
        put(m, "自定义顶部图标、读数与玻璃背景", "Customize icons, readouts, and glass background");
        put(m, "点按滑块右侧数值可恢复默认。修改即时生效，无需 root。",
                "Tap the value next to a slider to reset. Changes apply immediately without root.");

        // 原生状态栏
        put(m, "原生状态栏", "Native Status Bar");
        put(m, "双卡信号堆叠", "Stacked Dual-SIM Signal");
        put(m, "双卡信号上下合并为一个图标，单卡保持原样",
                "Stack dual-SIM signal bars into one icon; single SIM unchanged");
        put(m, "当前仅在锁屏生效，顶栏由自定义状态栏接管",
                "Active on lock screen only; top bar uses custom status bar");
        put(m, "关闭自定义状态栏或锁屏同步后生效",
                "Turn off custom status bar or lock screen sync to use");
        put(m, "隐藏网络制式", "Hide network type");
        put(m, "不显示右侧 5G/4G 标，仅保留堆叠信号格",
                "Hide the 5G/4G badge on the right; keep stacked signal bars only");
        put(m, "网络制式字体", "Network type font");
        put(m, "网络制式大小", "Network type size");
        put(m, "调节右侧网络制式图标大小，缩放时保持居中平行",
                "Adjust the network type badge size on the right while staying centered");

        // 图标与样式
        put(m, "图标与样式", "Icons & Style");
        put(m, "实时预览", "Live preview");
        put(m, "状态栏效果预览", "Status bar preview");
        put(m, "双 WLAN", "Dual Wi-Fi");
        put(m, "5G 快充", "5G · Fast");
        put(m, "飞行模式", "Airplane");
        put(m, "单卡", "Single SIM");
        put(m, "无服务", "No service");
        put(m, "漫游", "Roaming");
        put(m, "圆角信号格、扇形 Wi-Fi 与横向电池。单卡一排，双卡上下排列。",
                "Rounded bars, fan-shaped Wi-Fi and a horizontal battery. Two SIMs use stacked rows.");
        put(m, "信号与电池", "Signal & battery");
        put(m, "大号网络制式", "Large network label");
        put(m, "使用移动数据时显示，空间不足时自动收起", "Show on mobile data when space permits");
        put(m, "漫游标记", "Roaming indicator");
        put(m, "任一卡漫游时显示 R", "Show R when either SIM is roaming");
        put(m, "电池内显示闪电", "Bolt inside battery");
        put(m, "关闭后在电池左侧显示闪电", "Turn off to show the bolt beside the battery");
        put(m, "附加读数", "Extra readouts");
        put(m, "沿用下方的网速和电池温度设置", "Use the network speed and temperature settings below");
        put(m, "整体大小", "Overall size");
        put(m, "移动信号", "Cellular signal");
        put(m, "横向电池", "Battery");
        put(m, "制式字重", "Network label weight");
        put(m, "电量字重", "Battery number weight");
        put(m, "图标间距", "Icon spacing");
        put(m, "信号与 Wi-Fi", "Signal to Wi-Fi");
        put(m, "Wi-Fi 与电池", "Wi-Fi to battery");
        put(m, "信号与制式", "Signal to label");
        put(m, "制式与电池", "Label to battery");
        put(m, "右侧留白", "Right inset");
        put(m, "图标垂直偏移", "Vertical icon offset");
        put(m, "左侧系统时钟", "System clock on the left");
        put(m, "时钟后状态图标", "Status icon after clock");
        put(m, "依次优先显示勿扰、静音、振动或闹钟", "Show the first active mode in order of priority – Do Not Disturb, silent, vibrate or alarm");
        put(m, "时钟大小", "Clock size");
        put(m, "时钟字重", "Clock weight");
        put(m, "时钟水平偏移", "Horizontal clock offset");
        put(m, "时钟垂直偏移", "Vertical clock offset");
        put(m, "0 跟随系统", "Set to 0 to use the system value");
        put(m, "导入 iOS-Signal 预设", "Import iOS-Signal preset");
        put(m, "粘贴 iOS-Signal 预设 JSON", "Paste an iOS-Signal JSON preset");
        put(m, "预设无效、无兼容项或超过 16 KiB", "Invalid preset, no compatible fields, or larger than 16 KiB");
        put(m, "写入 %d 项，跳过 %d 项。仅转换缩放、间距、时钟字号与字重、制式和闪电开关。应用前自动备份当前参数。",
                "Apply %d fields and skip %d. Supported fields include scales, gaps, clock size and weight, network label and bolt toggles. Your current settings will be backed up first.");
        put(m, "导入 iOS 预设前", "Before iOS import");
        put(m, "已应用兼容参数", "Compatible settings applied");
        put(m, "显示", "Display");
        put(m, "大小", "Size");
        put(m, "间距", "Gaps");
        put(m, "时钟", "Clock");
        put(m, "时间移至右侧时，请在下方调整读数大小", "For a right-side clock, adjust the readout size below");

        put(m, "图标样式", "Icon style");
        put(m, "圆环", "Ring");
        put(m, "三层环", "Triple");
        put(m, "双侧点", "Side Dots");
        put(m, "自定义", "Custom");

        put(m, "外圈显示电量，下方显示双卡信号", "Battery on outer ring, dual-SIM signals below");
        put(m, "两圈内环分别显示双卡信号", "Two inner rings show dual-SIM signals");
        put(m, "双卡信号分列圆环左右", "Dual-SIM signals placed on both sides");
        put(m, "左右排布图标，底边可放信号点", "Icons side by side, with optional signal dots at bottom");
        put(m, "左右排布图标，上下边可独立放置图标或信号点", "Icons side by side, with independent icons or signal dots at the top and bottom");
        put(m, "选择外形并指定上、中、下槽位图标", "Pick a shape and assign top, middle, and bottom slots");

        put(m, "外形", "Shape");
        put(m, "胶囊", "Capsule");
        put(m, "正方形", "Square");
        put(m, "环外信号", "Outside");

        put(m, "R 角圆润度", "Corner roundness");
        put(m, "0% 保留旧轮廓，数值越大两端越圆", "0% keeps the previous shape; increase for rounder ends");
        put(m, "Wi-Fi 样式", "Wi-Fi style");
        put(m, "主、副 Wi-Fi 共用，开启锁屏同步时一并应用",
                "Used by both Wi-Fi icons and by the lock screen when sync is enabled");
        put(m, "圆润 · 类苹果", "Rounded · Apple-like");
        put(m, "小米风格", "Xiaomi style");
        put(m, "VIVO 四格", "VIVO · Four bands");
        put(m, "槽位图标", "Slot icons");
        put(m, "槽位大小", "Slot size");
        put(m, "上方图标", "Top icon");
        put(m, "中间图标", "Middle icon");
        put(m, "下方图标", "Bottom icon");
        put(m, "右侧图标", "Right icon");
        put(m, "左侧图标", "Left icon");

        put(m, "留空", "Empty");
        put(m, "电池样式", "Battery style");
        put(m, "经典", "Classic");
        put(m, "电量数字", "Battery level");
        put(m, "隐藏", "Hidden");
        put(m, "电池内", "Inside");
        put(m, "电池右侧", "Right");
        put(m, "电量与闪电", "Battery & Bolt");
        put(m, "自动网络", "Auto Network");
        put(m, "主 Wi-Fi", "Primary Wi-Fi");
        put(m, "副 Wi-Fi", "Secondary Wi-Fi");
        put(m, "网络制式", "Network Type");
        put(m, "卡 1 信号", "SIM 1 Signal");
        put(m, "卡 2 信号", "SIM 2 Signal");
        put(m, "充电闪电", "Charging Bolt");

        // 外观与大小
        put(m, "外观与大小", "Appearance & Size");
        put(m, "图标大小", "Icon size");
        put(m, "电量环粗细", "Battery ring thickness");
        put(m, "倍数", "Multiplier");
        put(m, "信号粗细", "Signal thickness");
        put(m, "按电量着色", "Battery status colors");
        put(m, "充电绿、省电黄、20% 以下红", "Green charging, yellow power save, red under 20%");
        put(m, "电量衰减方向", "Battery drain direction");
        put(m, "圆环从顶部起算，顺时针向右、逆时针向左；胶囊与正方形按上、下起点",
                "Rings start at the top, clockwise to the right or counter-clockwise to the left; capsule and square use the top or bottom start");
        put(m, "上·顺时针", "Top · CW");
        put(m, "下·顺时针", "Bottom · CW");
        put(m, "上·逆时针", "Top · CCW");
        put(m, "下·逆时针", "Bottom · CCW");

        // 显示与对齐
        put(m, "显示与对齐", "Display & Alignment");
        put(m, "双 Wi-Fi 图标", "Dual Wi-Fi icon");
        put(m, "合并 VPN 显示", "Merge VPN indicator");
        put(m, "VPN 连接时将主 Wi-Fi 或移动数据图标标蓝；没有可着色图标时保留系统 VPN 图标",
                "Tint the primary Wi-Fi or mobile data icon blue while a VPN is connected. Keep the system VPN icon when neither can be tinted.");
        put(m, "双 WLAN 连接时显示副 Wi-Fi", "Show secondary Wi-Fi when Dual WLAN is active");
        put(m, "应用于锁屏状态栏", "Apply to lock screen");
        put(m, "同步当前图标样式到锁屏", "Sync current icon style to the lock screen");
        put(m, "锚定中轴", "Center anchor");
        put(m, "跟随原生图标内容中轴，微调独立叠加", "Follow the native icon content center, with an independent offset");
        put(m, "垂直微调", "Vertical offset");
        put(m, "dp，正数下移、负数上移", "dp; positive moves down, negative moves up");
        put(m, "自定义图标与左侧系统图标间距", "Gap between custom icons and left system icons");
        put(m, "dp，负数拉近，正数拉远", "dp; negative pulls closer, positive moves farther away");

        // 时间与读数
        put(m, "时间与读数", "Time & Readouts");
        put(m, "时间移至右侧", "Move clock to right");
        put(m, "隐藏左侧时钟，显示在图标旁", "Hide left clock and show it next to the icon");
        put(m, "网速", "Network speed");
        put(m, "上下行合计", "Combined upload and download");
        put(m, "网速样式", "Speed style");
        put(m, "使用系统原生网速或自定义单行样式", "Use system native speed or custom single-line style");
        put(m, "系统原生", "System native");
        put(m, "电池温度", "Battery temperature");
        put(m, "文字大小", "Text size");

        // 液态玻璃背景
        put(m, "液态玻璃背景", "Liquid Glass Background");
        put(m, "显示玻璃背景", "Show glass background");
        put(m, "在状态栏下方叠加玻璃胶囊", "Overlay a glass capsule behind the status bar");
        put(m, "尺寸与底色", "Size & Tone");
        put(m, "背景高度", "Background height");
        put(m, "dp，不超过状态栏高度", "dp, up to status bar height");
        put(m, "底色", "Tone");
        put(m, "跟随", "Auto");
        put(m, "深色", "Dark");
        put(m, "浅色", "Light");
        put(m, "底色浓度", "Tint strength");
        put(m, "整体不透明度", "Overall opacity");
        put(m, "桌面", "Desktop");
        put(m, "Dock 栏", "Dock bar");
        put(m, "调节 Dock 栏的浓度、不透明度与模糊强度，仍由系统绘制", "Adjust Dock tint, opacity, and blur strength; the system still draws it");
        put(m, "按倍数调节 Dock 的浓度、不透明度与模糊强度，仍由系统绘制", "Scale Dock tint, opacity and blur strength; the system still draws it");
        put(m, "浓度", "Tint");
        put(m, "遮罩与底色的透明度倍数", "Multiplier for mask and plate alpha");
        put(m, "材质 alpha 倍数", "Material alpha multiplier");
        put(m, "模糊强度", "Blur strength");
        put(m, "1.00 为系统原值，只往下降", "1.00 is the system value; only lower values apply");
        put(m, "桌面小组件", "Desktop widgets");
        put(m, "调节小组件背景板的不透明度，仍由系统绘制", "Adjust widget plate opacity; the system still draws it");
        put(m, "背景不透明度", "Plate opacity");
        put(m, "深色背景文字（原白字）", "Text on dark backgrounds (originally white)");
        put(m, "浅色背景文字（原黑字）", "Text on light backgrounds (originally black)");
        put(m, "跟随系统", "System default");
        put(m, "输入六位 HEX 色值，例如 #FFAA00；留空则跟随系统。", "Enter a six-digit HEX color, such as #FFAA00, or leave blank to follow the system.");
        put(m, "请输入有效的六位 HEX 色值", "Enter a valid six-digit HEX color");
        put(m, "保存", "Save");
        put(m, "0.00 完全隐藏背景板，1.00 为原值", "0.00 hides the plate, 1.00 is the system value");
        put(m, "模糊与饱和度", "Blur & Saturation");
        put(m, "模糊半径", "Blur radius");
        put(m, "饱和度", "Saturation");
        put(m, "折射", "Refraction");
        put(m, "强度", "Intensity");
        put(m, "0 为关闭", "0 disables");
        put(m, "范围", "Range");
        put(m, "距边缘像素", "Pixels from edge");
        put(m, "边缘高光", "Edge Highlight");
        put(m, "宽度", "Width");
    }

    private static void put(Map<String, String> m, String zh, String en) {
        m.putIfAbsent(zh, en);
    }
}
