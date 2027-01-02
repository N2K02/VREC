#!/usr/bin/env python3
"""Guard the public release contract without Android builds or credentials."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
REVIEWED_UPDATER = "0.1.0-exp-3de2e7f2c331"
UPDATER_SHA256 = "e43e422e92539bf870eb2dd0bd4e2c20a121e082e5e4bb79f49e06c5e6b4451f"

def supported_updater_version(version):
    return version == REVIEWED_UPDATER or (
        bool(re.fullmatch(r"\d+\.\d+\.\d+", version))
        and tuple(map(int, version.split('.'))) >= (0, 1, 34)
    )

class PublicReleaseContract(unittest.TestCase):
    def test_emulator_validation_is_manual_only(self):
        validation = (ROOT / '.github/workflows/validate-pr.yml').read_text()
        self.assertIn('  workflow_dispatch:', validation)
        self.assertIn("  emulator:\n    # Real-device verification is preferred; opt in to emulator runtime testing manually.\n    if: github.event_name == 'workflow_dispatch'", validation)
        self.assertIn('testDebugUnitTest', validation)
        self.assertIn('android-emulator-runner', validation)

    def test_token_free_source(self):
        for p in (ROOT / '.github/workflows').glob('*.yml'):
            source = p.read_text()
            self.assertNotIn('secrets.ANDROID_DISTRIBUTION_TOKEN', source, str(p))
            self.assertNotIn('publish-distribution.sh', source, str(p))
        self.assertFalse((ROOT / '.github/scripts/publish-distribution.sh').exists())

    def test_runtime_uses_public_release_adapter(self):
        build = (ROOT / 'app/build.gradle.kts').read_text()
        versions = re.findall(r'\b(?:implementation|api|compileOnly|runtimeOnly|\w+Implementation)\s*\(\s*["\x27]dev\.n2k02:updater:([^"\x27]+)["\x27]\s*\)', build)
        self.assertTrue(versions)
        self.assertTrue(all(supported_updater_version(v) for v in versions))
        if REVIEWED_UPDATER in versions:
            self.assertEqual(set(versions), {REVIEWED_UPDATER})
            self.assertIn(UPDATER_SHA256, build)
            self.assertIn("dependsOn(verifyExperimentalUpdaterArtifact)", build)
            self.assertIn("dependsOn(verifyNetworkCoreArtifact)", build)
            self.assertIn('check(aar.getEntry("jni/$abi/libn2k02_updater_metadata.so") == null)', build)
        for p in (ROOT / 'app/src').rglob('*.kt'):
            if '/test/' not in str(p):
                self.assertNotIn('publishedSource = PublishedUpdateSource(', p.read_text(), str(p))

    def test_exact_experimental_public_adapter_pin_only(self):
        for version in (REVIEWED_UPDATER, "0.1.34", "0.1.54"):
            self.assertTrue(supported_updater_version(version))
        for version in ("0.1.0-exp-11a68d0c2f74", "0.1.0-exp-f5b2db900457", "0.1.0-exp-80a6fbed752f", "0.1.0-exp-c34ddeea1260", "0.1.0-exp-a75ac468a5bf", "0.1.0-exp-15094e780544", "0.1.0-exp-latest", "0.1.+", "0.1.33", "latest.release", "0.1.54-SNAPSHOT"):
            self.assertFalse(supported_updater_version(version))

    def test_stable_has_one_automatic_trigger(self):
        build = (ROOT / '.github/workflows/build.yml').read_text()
        events = re.search(r'(?m)^on:\n((?:[ \t].*\n)+)', build).group(1)
        self.assertEqual(
            set(re.findall(r'(?m)^  (\w+):', events)),
            {'push', 'pull_request', 'workflow_dispatch'},
        )
        self.assertRegex(events, r'(?m)^  push:\n    branches: \[\s*main\s*\]$')
        self.assertRegex(
            events, r'(?m)^    types: \[opened, synchronize, reopened\]$'
        )
        self.assertNotIn('pull_request_target', build)
        self.assertIn(
            "github.event_name != 'pull_request' || "
            "(github.event.pull_request.head.repo.full_name == github.repository",
            build,
        )

    def test_bot_pr_uses_non_publishing_validation(self):
        workflows = ROOT / '.github/workflows'
        build = (workflows / 'build.yml').read_text()
        verify = (workflows / 'validate-pr.yml').read_text()
        release_gate = re.search(r"(?m)^  build:\n(?:    [^\n]+\n)*?    if: ([^\n]+)", build).group(1)
        self.assertIn("github.event.pull_request.head.repo.full_name == github.repository", release_gate)
        self.assertIn("github.actor != 'dependabot[bot]'", release_gate)
        self.assertIn("!startsWith(github.event.pull_request.head.ref, 'dependabot/')", release_gate)
        self.assertRegex(verify, r"(?m)^  pull_request:$")
        self.assertRegex(verify, r"(?m)^  contents: read$")
        self.assertRegex(verify, r"(?m)^  packages: read$")
        self.assertNotIn("contents: write", verify)
        self.assertNotIn("secrets.SIGNING_", verify)
        self.assertNotIn("secrets.ANDROID_SIGNING_", verify)
        self.assertNotIn("gh release", verify)
        self.assertIn("testDebugUnitTest", verify)
        self.assertIn("assembleDebug", verify)

    def test_telecom_observer_only_enabled_on_supported_android(self):
        main = ROOT / 'app/src/main'
        manifest = ET.parse(main / 'AndroidManifest.xml')
        android = '{http://schemas.android.com/apk/res/android}'
        tools = '{http://schemas.android.com/tools}'
        service = next(s for s in manifest.findall('./application/service')
                       if s.get(android + 'name') == '.calls.VrecInCallService')
        self.assertEqual(service.get(android + 'enabled'), '@bool/vrec_in_call_service_enabled')
        self.assertEqual(service.get(android + 'permission'), 'android.permission.BIND_INCALL_SERVICE')
        self.assertEqual(service.get(tools + 'targetApi'), '31')
        for subdir, enabled in [('values', 'false'), ('values-v31', 'true')]:
            resources = ET.parse(main / 'res' / subdir / 'calls.xml')
            node = resources.find("./bool[@name='vrec_in_call_service_enabled']")
            self.assertIsNotNone(node)
            self.assertEqual(node.text, enabled)

    def test_navigation_icons_are_qualified_for_api_27(self):
        res = ROOT / 'app/src/main/res'
        item = "./style/item[@name='android:windowLightNavigationBar']"
        for qualifier, light_icons in [('values', 'true'), ('values-night', 'false')]:
            self.assertIsNone(ET.parse(res / qualifier / 'themes.xml').find(item))
            modern = ET.parse(res / (qualifier + '-v27') / 'themes.xml').find(item)
            self.assertIsNotNone(modern)
            self.assertEqual(modern.text, light_icons)

    def test_platform_api_guards_preserve_legacy_paths(self):
        java = ROOT / 'app/src/main/java/com/vrec/app'
        metadata = (java / 'calls/CallMetadataResolver.kt').read_text()
        self.assertIn('if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)', metadata)
        self.assertIn('else PlatformPeople(null, emptyList())', metadata)
        self.assertIn('extras.getBundle("android.callPersonCompat")', metadata)
        self.assertIn('@RequiresApi(Build.VERSION_CODES.P)', metadata)
        shell = (java / 'experimental/daemon/ExperimentalCaptureDaemon.kt').read_text()
        self.assertIn('@RequiresApi(Build.VERSION_CODES.Q)', shell)
        self.assertIn('if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&', shell)

    def test_curated_release_notes_are_bounded_and_channel_specific(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location("release_notes", ROOT / ".github/scripts/release_notes.py")
        notes = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(notes)
        raw = (ROOT / "RELEASE_NOTES.md").read_text(encoding="utf-8")
        experimental = notes.render(raw, "Experimental")
        stable = notes.render(raw, "Stable")
        self.assertNotEqual(experimental, stable)
        self.assertEqual(experimental.splitlines(), raw.split("## Stable")[0].strip().splitlines()[2:])
        self.assertEqual(stable.splitlines(), raw.split("## Stable")[1].strip().splitlines())
        for bad in ("", raw + "\n## Experimental\n", raw + "\nuncategorized", raw + "x" * 8193,
                    raw.replace("- Improved:", "- unknown:", 1)):
            with self.assertRaises(ValueError):
                notes.render(bad, "Experimental")
        with self.assertRaises(ValueError):
            notes.render(raw, "Unspecified")
        build = (ROOT / ".github/workflows/build.yml").read_text()
        self.assertIn('channel=Experimental; else channel=Stable', build)
        self.assertIn('python3 .github/scripts/release_notes.py "$channel"', build)
        self.assertNotIn("git log --no-merges", build)

    def test_installer_build_commit_metadata(self):
        build = (ROOT / ".github/workflows/build.yml").read_text()
        self.assertIn("printf '_Built from `%s`_\\n' \"${BUILD_COMMIT::7}\"", build)
        self.assertTrue(build.startswith("name: Build APK\n"))
        self.assertNotIn('echo "_Built from ${BUILD_COMMIT::7}', build)

    def test_both_channels_keep_real_version_metadata(self):
        workflows = [p.read_text() for p in (ROOT / '.github/workflows').glob('*.yml')]
        publishers = [t for t in workflows if '--notes-file release-notes.md' in t or 'body_path: release-notes.md' in t]
        self.assertTrue(publishers)
        for t in publishers:
            self.assertIn('Version code:', t)
            self.assertIn('--prerelease', t)
            self.assertIn('--latest=false', t)
            self.assertRegex(t, r'(make_latest: true|--latest[)\s])')

if __name__ == '__main__':
    unittest.main()
