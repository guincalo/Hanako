import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


class StringKeysTest(unittest.TestCase):
    def test_duplicates(self):
        checker = Path(__file__).with_name("check_string_keys.py")
        key = '<string name="Hello">hello</string>'
        cases = (
            ({"values/strings.xml": key}, 0),
            ({"values/strings.xml": key + key}, 1),
            ({"values/strings.xml": key, "values/extra_strings.xml": key}, 1),
            ({"values/strings.xml": key, "values-ru/strings.xml": key + key}, 0),
        )
        for files, expected in cases:
            with self.subTest(files=files), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                for name, body in files.items():
                    path = root / "TMessagesProj/src/main/res" / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text("<resources>" + body + "</resources>", encoding="utf-8")
                result = subprocess.run(
                    [sys.executable, str(checker), str(root)], capture_output=True, text=True
                )
                self.assertEqual(expected, result.returncode, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
