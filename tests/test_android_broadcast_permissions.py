"""Static security regression checks for Android app-internal broadcasts."""

from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
MANIFEST = ANDROID / "app" / "src" / "main" / "AndroidManifest.xml"
APP_ID_PERMISSION = "${applicationId}.permission.INTERNAL_CONTROL"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def broadcast_calls(source):
    calls = []
    cursor = 0
    while True:
        start = source.find("sendBroadcast(", cursor)
        if start < 0:
            return calls
        open_index = source.find("(", start)
        depth = 0
        quote = None
        escaped = False
        for index in range(open_index, len(source)):
            char = source[index]
            if quote:
                if escaped:
                    escaped = False
                elif char == "\\\\":
                    escaped = True
                elif char == quote:
                    quote = None
                continue
            if char in ("\\\"", "'"):
                quote = char
            elif char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
                if depth == 0:
                    calls.append(source[open_index + 1:index])
                    cursor = index + 1
                    break
        else:
            raise AssertionError("Unbalanced sendBroadcast call")


class AndroidBroadcastPermissionTests(unittest.TestCase):
    def test_internal_signature_permission_is_declared_and_requested(self):
        manifest = ET.parse(MANIFEST).getroot()
        declared = manifest.findall("permission")
        requested = manifest.findall("uses-permission")
        permission = next(
            (
                item for item in declared
                if item.attrib.get(ANDROID_NS + "name") == APP_ID_PERMISSION
            ),
            None,
        )
        self.assertIsNotNone(permission)
        self.assertEqual(permission.attrib.get(ANDROID_NS + "protectionLevel"), "signature")
        self.assertTrue(any(
            item.attrib.get(ANDROID_NS + "name") == APP_ID_PERMISSION for item in requested
        ))

    def test_service_receivers_require_internal_permission_on_all_supported_apis(self):
        receiver_files = (
            ANDROID / "app/src/main/java/com/m1stor/hhtmobile/overlay/OverlayService.kt",
            ANDROID / "app/src/main/java/com/m1stor/hhtmobile/capture/ScreenCaptureService.kt",
        )
        for path in receiver_files:
            source = path.read_text(encoding="utf-8")
            self.assertIn("AppActions.INTERNAL_CONTROL_PERMISSION", source, str(path))
            self.assertNotRegex(
                source,
                r"registerReceiver\\s*\\(\\s*\\w+\\s*,\\s*filter\\s*\\)",
                str(path),
            )

    def test_every_internal_broadcast_sender_attaches_receiver_permission(self):
        sender_files = (
            ANDROID / "app/src/main/java/com/m1stor/hhtmobile/overlay/OverlayService.kt",
            ANDROID / "app/src/main/java/com/m1stor/hhtmobile/capture/ScreenCaptureService.kt",
            ANDROID / "app/src/main/java/com/m1stor/hhtmobile/MainActivity.kt",
            ANDROID / "app/src/main/java/com/m1stor/hhtmobile/taps/TapAccessibilityService.kt",
        )
        for path in sender_files:
            calls = broadcast_calls(path.read_text(encoding="utf-8"))
            self.assertTrue(calls, f"No sendBroadcast calls found in {path}")
            for call in calls:
                self.assertIn("AppActions.INTERNAL_CONTROL_PERMISSION", call, str(path))


if __name__ == "__main__":
    unittest.main()
