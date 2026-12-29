"""Inventory configuration keys and reject unaccounted-for parameter-sharing omissions."""

import argparse
import json
from pathlib import Path
import re


PACKAGE = "io/github/luze0y/fucsuperx"
LOCAL_SETTINGS = {
    "recents_hide_clear": "保留为设备本地偏好：多任务隐藏清除栏保留本机。",
    "recents_corner": "保留为设备本地偏好：多任务圆角开关保留本机。",
    "recents_corner_radius": "保留为设备本地偏好：多任务圆角大小保留本机。",
    "sb_capsule_center": "保留为设备本地偏好：状态栏锚定中轴保留本机。",
    "sb_capsule_offset": "保留为设备本地偏好：状态栏垂直微调保留本机。",
    "sb_burn_in": "状态栏防烧屏开关仅保存在本机。",
    "sb_burn_in_mode": "防烧屏应用范围仅保存在本机。",
    "sb_burn_in_pkgs": "防烧屏应用名单仅保存在本机。",
    "island_glass_debug": "诊断日志由本机控制，导入参数包不改变日志策略。",
    "settings_entry": "系统设置首页入口属于本机集成偏好。",
    "ui_lang": "界面语言属于本机使用偏好。",
    "updater_no_autocheck": "系统更新策略由本机控制，导入参数包不改变升级检查策略。",
    "nc_background_image": "本机图片文件标识；参数包保存背景来源与同步选项，图片文件由本机管理。",
}


def without_comments(source):
    token = r'"(?:\\.|[^"\\])*"|//[^\n]*|/\*[\s\S]*?\*/'
    return re.sub(token, lambda m: m[0] if m[0].startswith('"') else re.sub(r"[^\n]", " ", m[0]), source)


def schema(source):
    body = source.split("static final String[][][] KEYS = {", 1)[1].split("\n    };", 1)[0]
    sections = re.findall(r"^            \{\n(.*?)^            \},?\s*$", body, re.M | re.S)
    if len(sections) != 4:
        raise RuntimeError("Cannot identify the four parameter groups")
    values = {}
    groups = {}
    for section, letter, body in zip(("island", "sysglass", "nc", "sb"), "isnb", sections):
        rows = re.findall(r'\{\s*"([^"]*)"\s*,\s*("[^"]*"|[A-Za-z0-9_.]+)\s*\}', body)
        groups[section] = 0
        for index, (key, default) in enumerate(rows, 1):
            if not key:
                continue
            if key in values:
                raise RuntimeError("Duplicate shared key: " + key)
            if default == "PanelBlurFps.SYSTEM":
                default = '"system"'
            if not default.startswith('"'):
                raise RuntimeError("Unknown schema default expression: " + default)
            values[key] = {"group": section, "code": letter + str(index), "default": json.loads(default)}
            groups[section] += 1
    return values, groups


def audit(project):
    folder = project / "src" / PACKAGE
    sources = {path.name: without_comments(path.read_text(encoding="utf-8")) for path in folder.glob("*.java")}
    shared, groups = schema(sources["Pack.java"])
    references = {}

    def add(key, name, offset):
        if key.endswith("_"):
            return  # A concatenated prefix, rather than a complete property name.
        location = name + ":" + str(sources[name][:offset].count("\n") + 1)
        references.setdefault(key, set()).add(location)

    for name, source in sources.items():
        if name == "Pack.java":
            continue
        for match in re.finditer(r'"persist\.land\.([a-z_]+)"', source):
            add(match[1], name, match.start())
    for name in ("SbCapsule.java", "SystemGlass.java", "LauncherDock.java"):
        for match in re.finditer(r'\b(?:flag|num)\("([a-z_]+)"', sources[name]):
            add(match[1], name, match.start())
    status = sources["StatusBarPage.java"]
    for match in re.finditer(r'\b(?:key|save|flag|number)\("(_[a-z_]+)"', status):
        add("sb_capsule" + match[1], "StatusBarPage.java", match.start())
    for match in re.finditer(r'"(_zone_(?:top|mid|bot|upper))"', status):
        add("sb_capsule" + match[1] + "_size", "StatusBarPage.java", match.start())
    # IosLayout builds keys from its prefix, including separate style and digit choices.
    ios = sources["IosLayout.java"]
    for match in re.finditer(r'(?:\b(?:scale|enabled|weight|value|gap)\(get,\s*|PREFIX\s*\+\s*)"([a-z_]+)"', ios):
        add("sb_capsule_ios_" + match[1], "IosLayout.java", match.start())
    missing = sorted(references.keys() - shared.keys() - LOCAL_SETTINGS.keys())
    overlap = sorted(shared.keys() & LOCAL_SETTINGS.keys())
    unreferenced = sorted(shared.keys() - references.keys())
    stale_exclusions = sorted(LOCAL_SETTINGS.keys() - references.keys())
    passed = not (missing or overlap or unreferenced or stale_exclusions)
    return {
        "status": "PASS" if passed else "FAIL",
        "source_configuration_keys": len(references),
        "shared_parameters": len(shared),
        "groups": groups,
        "unaccounted_for_keys": missing,
        "shared_local_only_keys": overlap,
        "unreferenced_shared_keys": unreferenced,
        "stale_local_exclusions": stale_exclusions,
        "parameters": {key: dict(value, references=sorted(references.get(key, ()))) for key, value in sorted(shared.items())},
        "local_settings": {key: {"reason": reason, "references": sorted(references.get(key, ()))}
                           for key, reason in sorted(LOCAL_SETTINGS.items())},
        "limitations": ["Static source inventory of literal keys and the existing key-construction helpers; no device access or image export."],
    }


def markdown_report(report):
    lines = ["# 参数包配置覆盖报告", "",
             f"结果：**{report['status']}**。核对 {report['source_configuration_keys']} 项配置，"
             f"其中 {report['shared_parameters']} 项参与分享与本地参数备份，"
             f"{len(report['local_settings'])} 项保留本机。", "",
             "此报告由源码静态检查生成。参数编号沿用已有分享码；自选图片文件不进入参数包。", ""]
    names = {"island": "原子岛", "sysglass": "系统液态玻璃与桌面", "nc": "通知中心", "sb": "状态栏"}
    for group, label in names.items():
        lines += [f"## {label}（{report['groups'][group]} 项）", "",
                  "| 编号 | 配置键 | 默认值 |", "| --- | --- | --- |"]
        settings = [(key, value) for key, value in report["parameters"].items() if value["group"] == group]
        for key, value in sorted(settings, key=lambda item: int(item[1]["code"][1:])):
            default = value["default"] if value["default"] else '""（空列表）'
            lines.append(f"| `{value['code']}` | `{key}` | `{default}` |")
        lines.append("")
    lines += ["## 保留本机的配置", "", "| 配置键 | 原因 |", "| --- | --- |"]
    for key, value in report["local_settings"].items():
        lines.append(f"| `{key}` | {value['reason']} |")
    lines += ["", "未归类配置：" + ("、".join(report["unaccounted_for_keys"]) or "无。"), "",
              "检查范围：Java 源码中的完整配置键，以及当前状态栏、玻璃和 Dock 的动态键构造方式。",
              "本报告不包含手机数据、LSPosed 实机同步结果或运行时 Hook 验证。", ""]
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--output", type=Path)
    parser.add_argument("--markdown", type=Path)
    args = parser.parse_args()
    report = audit(args.project.resolve())
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if args.markdown:
        args.markdown.parent.mkdir(parents=True, exist_ok=True)
        args.markdown.write_text(markdown_report(report), encoding="utf-8")
    print(json.dumps({key: value for key, value in report.items() if key not in ("parameters", "local_settings")}, indent=2))
    if report["status"] != "PASS":
        raise SystemExit(1)


if __name__ == "__main__":
    main()
