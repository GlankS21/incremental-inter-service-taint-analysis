"""vkr_taint.py never reads a tool error as findings: a run of incremental.py that stops before its
report exits 3, also when it exited 1 (the status of new findings) and an earlier report is in --out."""
import contextlib
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), os.pardir, 'scripts'))
os.environ.setdefault('JAVA_HOME', os.path.dirname(os.path.abspath(__file__)))
import vkr_taint  # noqa: E402


def main(*args, code=1):
    """vkr_taint.main() with incremental.py stubbed to exit `code` without writing a report."""
    with mock.patch.object(sys, 'argv', ['vkr-taint', *args]), \
            mock.patch.object(vkr_taint, 'missing_artifacts', return_value=None), \
            mock.patch.object(vkr_taint.subprocess, 'run',
                              return_value=subprocess.CompletedProcess([], code)), \
            contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
        try:
            vkr_taint.main()
        except SystemExit as e:
            return e.code
    return 0


class ToolErrorTest(unittest.TestCase):

    def test_a_stale_report_is_not_taken_for_this_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = os.path.join(tmp, 'out')
            os.makedirs(out)
            for name in ('vkr-taint-report.json', 'vkr-taint.sarif'):
                with open(os.path.join(out, name), 'w', encoding='utf-8') as f:
                    json.dump({'chains': ['old']}, f)
            code = main(tmp, '--build', 'none', '--work', os.path.join(tmp, 'work'), '--out', out)
            self.assertEqual(code, 3)
            self.assertEqual(os.listdir(out), [])

    def test_a_bad_argument_exits_3(self):
        self.assertEqual(main('--no-such-option'), 3)


if __name__ == '__main__':
    unittest.main()
