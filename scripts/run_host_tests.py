"""Run source coverage, pure Java regressions and compiled preference integration tests without a device."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess

from check_pack_coverage import audit, markdown_report


PACKAGE = "io/github/luze0y/fucsuperx/"


def run(command, project, env):
    result = subprocess.run([str(value) for value in command], cwd=project, env=env,
                            capture_output=True, text=True, encoding="utf-8", errors="replace", check=False)
    if result.returncode:
        raise RuntimeError("Host test failed:\n" + result.stdout + result.stderr)
    return result.stdout.strip()


def run_tests(project, module_classes, android_jar, java, javac):
    output = project / "build/validation"
    pure_classes, integration_classes = output / "classes", output / "preferences-classes"
    for folder in (output, output / "tmp", output / "home", pure_classes, integration_classes):
        folder.mkdir(parents=True, exist_ok=True)
    # Clear previous test classes so removed tests or stale host stubs cannot affect results.
    for folder in (pure_classes, integration_classes):
        shutil.rmtree(folder)
        folder.mkdir()
    coverage = audit(project)
    (output / "pack-coverage.json").write_text(json.dumps(coverage, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (output / "pack-coverage.md").write_text(markdown_report(coverage), encoding="utf-8")
    if coverage["status"] != "PASS":
        raise RuntimeError("Parameter-sharing coverage failed: " + json.dumps(coverage, ensure_ascii=False))

    env = os.environ.copy()
    env.update(TEMP=str(output / "tmp"), TMP=str(output / "tmp"), TMPDIR=str(output / "tmp"))
    env.pop("JAVA_TOOL_OPTIONS", None)
    env.pop("JDK_JAVA_OPTIONS", None)
    vm = ["-XX:-UsePerfData", "-Djava.io.tmpdir=" + str(output / "tmp"), "-Duser.home=" + str(output / "home")]
    compiler = [str(javac), *("-J" + value for value in vm), "-encoding", "UTF-8", "--release", "17"]
    tests = project / "tests" / PACKAGE
    pure_sources = [tests / (name + ".java") for name in (
        "HostRegressionTest", "WifiGeometryRenderTest", "PackSharingTest")]
    run([*compiler, "-cp", module_classes, "-d", pure_classes, *pure_sources], project, env)
    pure_cp = os.pathsep.join(map(str, (pure_classes, module_classes)))
    regression = run([java, *vm, "-cp", pure_cp, "io.github.luze0y.fucsuperx.HostRegressionTest"], project, env)
    sharing = run([java, *vm, "-cp", pure_cp, "io.github.luze0y.fucsuperx.PackSharingTest"], project, env)
    geometry = run([java, *vm, "-Djava.awt.headless=true", "-cp", pure_cp,
                    "io.github.luze0y.fucsuperx.WifiGeometryRenderTest", output / "wifi-styles.png"], project, env)

    libraries = [project / "libs/libxposed-service-102.jar", project / "libs/libxposed-interface-102.jar"]
    integration_cp = os.pathsep.join(map(str, (integration_classes, pure_classes, module_classes, android_jar, *libraries)))
    host_stubs = sorted((project / "tests/host-stubs").rglob("*.java"))
    run([*compiler, "-cp", integration_cp, "-d", integration_classes, *host_stubs,
         tests / "MemoryPreferences.java", tests / "PreferencesIntegrationTest.java",
         project / "tests/IosCheck.java"], project, env)
    status_bar = run([java, *vm, "-cp", integration_cp,
                      "io.github.luze0y.fucsuperx.IosCheck"], project, env)
    preferences = run([java, *vm, "-cp", integration_cp,
                       "io.github.luze0y.fucsuperx.PreferencesIntegrationTest"], project, env)
    report = {
        "status": "PASS", "host_regression_tests": regression, "pack_sharing_tests": sharing,
        "status_bar_tests": status_bar,
        "preference_integration_tests": preferences, "wifi_geometry_tests": geometry,
        "configuration_keys": coverage["source_configuration_keys"], "shared_parameters": coverage["shared_parameters"],
        "local_parameters": len(coverage["local_settings"]), "unaccounted_for_keys": coverage["unaccounted_for_keys"],
        "device_accessed": False,
        "limitations": ["Preference tests use host fakes for SharedPreferences, Android scheduling and the Xposed entry point.",
                        "No LSPosed Binder synchronization, Android rendering, device installation or runtime Hook testing."],
    }
    (output / "host-tests.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--classes", type=Path, required=True)
    parser.add_argument("--android-jar", type=Path, required=True)
    parser.add_argument("--java", type=Path, default=shutil.which("java"), required=shutil.which("java") is None)
    parser.add_argument("--javac", type=Path, default=shutil.which("javac"), required=shutil.which("javac") is None)
    args = parser.parse_args()
    report = run_tests(args.project.resolve(), args.classes.resolve(), args.android_jar.resolve(), args.java.resolve(), args.javac.resolve())
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
