import hashlib
import hmac
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
APP_DIR = REPO_ROOT / "app"
MAIN_SRC = APP_DIR / "src" / "main"
KOTLIN_ROOT = MAIN_SRC / "kotlin" / "com" / "example" / "bedtimebridge"
TEST_SRC = APP_DIR / "src" / "test" / "kotlin" / "com" / "example" / "bedtimebridge"


class TestBedtimeBridgeManifestAndBuild(unittest.TestCase):
    def test_android_manifest_permissions_and_dock_receiver(self):
        manifest_path = MAIN_SRC / "AndroidManifest.xml"
        tree = ET.parse(manifest_path)
        root = tree.getroot()
        ns = {"android": "http://schemas.android.com/apk/res/android"}
        attr = "{http://schemas.android.com/apk/res/android}name"

        perms = {el.attrib.get(attr) for el in root.findall("uses-permission")}
        required_perms = {
            "android.permission.INTERNET",
            "android.permission.WAKE_LOCK",
            "android.permission.RECORD_AUDIO",
            "android.permission.BLUETOOTH_SCAN",
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.ACCESS_NOTIFICATION_POLICY",
        }
        self.assertTrue(required_perms.issubset(perms), f"Missing permissions: {required_perms - perms}")

        app_el = root.find("application")
        self.assertIsNotNone(app_el)
        main_act = app_el.find("activity")
        self.assertIsNotNone(main_act)
        self.assertEqual(main_act.attrib.get("{http://schemas.android.com/apk/res/android}showWhenLocked"), "true")
        self.assertEqual(main_act.attrib.get("{http://schemas.android.com/apk/res/android}turnScreenOn"), "true")

        receiver = app_el.find("receiver")
        self.assertIsNotNone(receiver)
        self.assertEqual(receiver.attrib.get(attr), ".receiver.BedtimeDockReceiver")
        actions = {a.attrib.get(attr) for a in receiver.findall(".//action")}
        for expected in (
            "android.intent.action.ACTION_POWER_CONNECTED",
            "android.intent.action.ACTION_DOCK_EVENT",
            "android.intent.action.BOOT_COMPLETED",
            "android.intent.action.LOCKED_BOOT_COMPLETED",
        ):
            self.assertIn(expected, actions)

    def test_gradle_build_config_and_junit_dependency(self):
        gradle_text = (APP_DIR / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('applicationId = "com.example.bedtimebridge"', gradle_text)
        self.assertIn("testImplementation(libs.junit.jupiter)", gradle_text)
        self.assertIn("useJUnitPlatform()", gradle_text)
        self.assertRegex(gradle_text, r'versionName\s*=\s*"\d+\.\d+"')
        self.assertRegex(gradle_text, r"versionCode\s*=\s*\d+")

    def test_github_actions_workflow_enforces_unit_and_contract_tests_before_apk(self):
        wf = (REPO_ROOT / ".github" / "workflows" / "build-apk.yml").read_text(encoding="utf-8")
        self.assertIn("pull_request:", wf)
        idx_junit = wf.find("./gradlew testDebugUnitTest")
        idx_contract = wf.find("python3 -m unittest discover -s tests")
        idx_apk = wf.find("./gradlew assembleDebug")
        self.assertGreater(idx_junit, 0, "Workflow must run ./gradlew testDebugUnitTest")
        self.assertGreater(idx_contract, 0, "Workflow must run Python contract tests")
        self.assertGreater(idx_apk, idx_junit, "Unit tests must gate APK assembly")
        self.assertGreater(idx_apk, idx_contract, "Contract tests must gate APK assembly")
        self.assertIn("if: github.event_name != 'pull_request'", wf)


class TestBedtimeBridgeDomainInvariants(unittest.TestCase):
    def test_kotlin_policy_and_junit_files_exist_with_balanced_braces(self):
        kt_files = list(KOTLIN_ROOT.rglob("*.kt")) + list(TEST_SRC.rglob("*.kt"))
        self.assertGreaterEqual(len(kt_files), 8)
        self.assertTrue((KOTLIN_ROOT / "util" / "BedtimePolicies.kt").exists())
        self.assertTrue((TEST_SRC / "BedtimePoliciesTest.kt").exists())

        for kt in kt_files:
            src = kt.read_text(encoding="utf-8")
            # Strip string literals and line comments in one pass so "https://..." isn't treated as a comment
            cleaned = re.sub(r'"(?:\\.|[^"\\])*"|//.*', lambda m: '""' if m.group(0).startswith('"') else "", src)
            self.assertEqual(
                cleaned.count("{"),
                cleaned.count("}"),
                f"Unbalanced braces in {kt.name}",
            )

    def test_unified_715_am_ok_to_wake_and_3s_toddler_touch_lock(self):
        policies = (KOTLIN_ROOT / "util" / "BedtimePolicies.kt").read_text(encoding="utf-8")
        main_act = (KOTLIN_ROOT / "MainActivity.kt").read_text(encoding="utf-8")
        dock_rx = (KOTLIN_ROOT / "receiver" / "BedtimeDockReceiver.kt").read_text(encoding="utf-8")

        self.assertIn("OK_TO_WAKE_START_MINUTE = 7 * 60 + 15", policies)
        self.assertIn("DOCK_WINDOW_END_MINUTE = 7 * 60 + 15", policies)
        self.assertIn("BedtimePolicies.resolveSleepClockPhase(", main_act)
        self.assertIn("SleepClockPhase.OK_TO_WAKE", main_act)
        self.assertIn("BedtimePolicies.isDockBedtimeWindow(", dock_rx)
        self.assertIn("val targetMs = 3000L", main_act)
        self.assertIn("7:15 AM", main_act)

    def test_oled_zero_blue_light_and_hardware_volume_preservation(self):
        policies = (KOTLIN_ROOT / "util" / "BedtimePolicies.kt").read_text(encoding="utf-8")
        main_act = (KOTLIN_ROOT / "MainActivity.kt").read_text(encoding="utf-8")
        tonie = (KOTLIN_ROOT / "util" / "TonieStoryEngine.kt").read_text(encoding="utf-8")
        sensor = (KOTLIN_ROOT / "util" / "SleepSensorManager.kt").read_text(encoding="utf-8")

        self.assertIn("Color(0xFF000000)", main_act)
        self.assertIn("0.035f", policies)
        # Hardware STREAM_MUSIC volume ceiling is disabled (returns null) to preserve user volume
        self.assertIn("BedtimePolicies.computeMaxNightStreamVolume(", tonie)
        self.assertIn("fun computeMaxNightStreamVolume(", policies)
        self.assertIn("): Int? {\n        return null", policies)
        # Parent BLE hardware offload filters remain intact
        self.assertIn("0x02b2", sensor)
        self.assertIn("F8:79:99:C0:48:28", sensor)

    def test_telemetry_uses_permanent_domain_with_override_and_no_stale_tunnels(self):
        policies = (KOTLIN_ROOT / "util" / "BedtimePolicies.kt").read_text(encoding="utf-8")
        sensor = (KOTLIN_ROOT / "util" / "SleepSensorManager.kt").read_text(encoding="utf-8")
        main_act = (KOTLIN_ROOT / "MainActivity.kt").read_text(encoding="utf-8")

        self.assertNotIn("trycloudflare.com", sensor)
        self.assertIn("https://telemetry.pepperpancoast.com/api/bedtime/telemetry", policies)
        self.assertIn("https://agy.pepperpancoast.com/api/bedtime/telemetry", policies)
        self.assertIn("BedtimePolicies.resolveTelemetryEndpoints(", sensor)
        self.assertIn("BedtimePolicies.capPendingTelemetryQueue(", sensor)
        self.assertIn("setTelemetryEndpointOverride", sensor)
        self.assertIn("setTelemetryEndpointOverride", main_act)

    def test_hmac_sha256_signing_parity_and_zero_hardcoded_keys(self):
        for kt in KOTLIN_ROOT.rglob("*.kt"):
            src = kt.read_text(encoding="utf-8")
            self.assertNotIn(
                "x-agy-key",
                src.lower(),
                f"Hardcoded x-agy-key must not appear in {kt.name}",
            )

        policies = (KOTLIN_ROOT / "util" / "BedtimePolicies.kt").read_text(encoding="utf-8")
        sensor = (KOTLIN_ROOT / "util" / "SleepSensorManager.kt").read_text(encoding="utf-8")
        main_act = (KOTLIN_ROOT / "MainActivity.kt").read_text(encoding="utf-8")
        policies_test = (TEST_SRC / "BedtimePoliciesTest.kt").read_text(encoding="utf-8")

        self.assertIn("HmacSHA256", policies)
        self.assertIn("X-AGY-Timestamp", policies)
        self.assertIn("X-AGY-Nonce", policies)
        self.assertIn("X-AGY-Signature", policies)
        self.assertIn('"$tsStr.$nonce.$body"', policies)

        self.assertIn("getTelemetrySigningSecret", sensor)
        self.assertIn("BedtimePolicies.buildSignedTelemetryHeaders(", sensor)
        self.assertIn("setTelemetrySigningSecret", main_act)

        vec1 = hmac.new(
            b"test-secret",
            b'1700000000.nonce-12345678.{"event":"BedMotion"}',
            hashlib.sha256,
        ).hexdigest()
        vec2 = hmac.new(
            b"bedtime-bridge-parity-key-2026",
            b'1765000000.11111111-2222-4333-8444-555555555555.{"event":"CrySpike","db":61.5}',
            hashlib.sha256,
        ).hexdigest()
        self.assertIn(vec1, policies_test)
        self.assertIn(vec2, policies_test)


if __name__ == "__main__":
    unittest.main()
