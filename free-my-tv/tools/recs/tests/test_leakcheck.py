"""tools/LeakCheck.java: a build to share is refused when a key or address of config.properties is in it."""
import os
import subprocess
import tempfile
import unittest
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
JAVA = os.path.join(os.environ['JAVA_HOME'], 'bin', 'java') if os.environ.get('JAVA_HOME') else 'java'


class LeakCheckTest(unittest.TestCase):
    def check(self, inside, config='tmdb_key = "s3cr3tKey"\nradarr_url=http://10.9.8.7:7878/\ncity=Porto\nwatchmode_key=\n'):
        with tempfile.TemporaryDirectory() as d:
            apk, props = os.path.join(d, 'a.apk'), os.path.join(d, 'config.properties')
            with zipfile.ZipFile(apk, 'w', zipfile.ZIP_DEFLATED) as z:
                z.writestr('classes.dex', inside)
            if config is not None:
                with open(props, 'w') as f:
                    f.write(config)
            r = subprocess.run([JAVA, os.path.join(ROOT, 'tools', 'LeakCheck.java'), apk, props], capture_output=True, text=True)
            self.assertNotIn('s3cr3tKey', r.stderr)
            return r.returncode, r.stderr

    def test_clean(self):
        self.assertEqual(self.check(b'nothing, Porto')[0], 0)

    def test_no_config(self):
        self.assertEqual(self.check(b's3cr3tKey', None)[0], 0)

    def test_leaks(self):
        code, said = self.check(b'\0\1s3cr3tKey\0')
        self.assertEqual(code, 1)
        self.assertIn('tmdb_key', said)
        self.assertEqual(self.check(b'x http://10.9.8.7:7878 y')[0], 1)
        self.assertEqual(self.check('s3cr3tKey'.encode('utf-16-le'))[0], 1)


if __name__ == '__main__':
    unittest.main()
