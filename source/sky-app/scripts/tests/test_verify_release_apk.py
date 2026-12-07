import os
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

GUARD = Path(__file__).resolve().parents[1] / "verify-release-apk.py"


class ReleaseGuardTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        tools = self.root / "sdk" / "build-tools" / "36.0.0"
        tools.mkdir(parents=True)
        aapt = tools / "aapt"
        aapt.write_text("""#!/usr/bin/env python3
import os, sys
if sys.argv[2] == 'badging':
    print(os.environ.get('BADGING', \"package: name='dev.planetarium.sky' versionCode='13' versionName='0.8.0'\"))
else:
    print(os.environ.get('FLAGS', 'E: application'))
""")
        aapt.chmod(0o755)
        signer = tools / "apksigner"
        signer.write_text("""#!/usr/bin/env python3
import os, sys
sys.exit(0 if os.environ.get('SIGNED') == '1' else 1)
""")
        signer.chmod(0o755)
        self.apk = self.root / "app.apk"
        self.make_apk()
        self.env = {**os.environ, "ANDROID_SDK_ROOT": str(self.root / "sdk")}

    def tearDown(self):
        self.temp.cleanup()

    def make_apk(self, dex=b"actual release code", extra=None):
        with zipfile.ZipFile(self.apk, "w") as archive:
            archive.writestr("classes.dex", dex)
            archive.writestr("AndroidManifest.xml", b"manifest")
            if extra:
                archive.writestr(extra, b"signature")

    def run_guard(self, *args, env=None):
        return subprocess.run([sys.executable, str(GUARD), str(self.apk), *args], env={**self.env, **(env or {})}, capture_output=True, text=True)

    def test_unsigned_release_passes(self):
        result = self.run_guard()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("unsigned", result.stdout)

    def test_wrong_identity_and_version_fail(self):
        result = self.run_guard(env={"BADGING": "package: name='dev.planetarium.sky.m1test' versionCode='13' versionName='0.8.0'"})
        self.assertNotEqual(result.returncode, 0)
        result = self.run_guard(env={"BADGING": "package: name='dev.planetarium.sky' versionCode='12' versionName='0.8.0'"})
        self.assertNotEqual(result.returncode, 0)

    def test_debug_or_diagnostic_content_fails(self):
        self.make_apk(dex=b"code m5_debug more")
        self.assertNotEqual(self.run_guard().returncode, 0)
        self.make_apk(dex=b"code template_ping more")
        self.assertNotEqual(self.run_guard().returncode, 0)
        self.make_apk()
        self.assertNotEqual(self.run_guard(env={"FLAGS": "A: android:debuggable(0x0101000f)=(type 0x12)0xffffffff"}).returncode, 0)
        self.make_apk(extra="leakcanary/injected.xml")
        self.assertNotEqual(self.run_guard().returncode, 0)

    def test_expected_signing_state_is_checked(self):
        self.assertNotEqual(self.run_guard(env={"SIGNED": "1"}).returncode, 0)
        self.assertNotEqual(self.run_guard("--expect-signed").returncode, 0)
        self.assertEqual(self.run_guard("--expect-signed", env={"SIGNED": "1"}).returncode, 0)
        self.make_apk(extra="META-INF/CERT.RSA")
        self.assertNotEqual(self.run_guard().returncode, 0)

    def test_invalid_apk_fails(self):
        self.apk.write_bytes(b"not an apk")
        self.assertNotEqual(self.run_guard().returncode, 0)


if __name__ == "__main__":
    unittest.main()
