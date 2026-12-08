"""incremental.py goes on when one service fails and reports it.

The services are stubbed below the orchestration (config generation, the Micans run and the summary);
the composition runs for real on a two-service HTTP model. The service "order" fails its analysis:
the run still analyses "cancel", lists "order" under "failed", a baseline chain through "order" goes
to "unchecked" (not "removed"), and with --gate the run exits 2.
"""
import contextlib
import io
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), os.pardir, 'scripts'))
os.environ.setdefault('JAVA_HOME', os.path.dirname(os.path.abspath(__file__)))  # summarize.py reads it at import
import incremental  # noqa: E402

CLIENT = 'http:cancel:CancelService#refund:57:GET order/{?}'
MODEL = {
    'endpoints': [], 'listeners': [], 'publishers': [], 'httpClients': [],
    'channels': [{'kind': 'HTTP', 'from': CLIENT, 'to': 'ep:order:GET /order/{id}',
                  'attributes': {'endpointPath': '/order/{id}'}}],
}
CANCEL = {'service': 'cancel', 'droppedLibrarySinks': 0, 'entries': [
    {'entry': 'ep:cancel:GET /refund/{id}', 'input': '0', 'exits': [
        {'kind': 'LOCAL', 'cwe': 'CWE-117', 'site': 'CancelController#refund:31'},
        {'kind': 'CHANNEL', 'channel': CLIENT, 'arg': 0}]}]}
LOCAL = 'ep:cancel:GET /refund/{id} <0>  CWE-117 @ CancelController#refund:31'
THROUGH_ORDER = ('ep:cancel:GET /refund/{id} <0>  --HTTP /order/{id}-->  ep:order:GET /order/{id} <0>  '
                 'CWE-117 @ OrderController#get:100')


TOOL = 't' * 16  # the tool key of the run (incremental.tool_key is stubbed)


def run(*args, baseline=None, failing=('order',), log='exit=1 seconds=0', stale=(), logs=None):
    """incremental.main() on the model above with the services stubbed: a service in failing fails its
    analysis and leaves the log text log, "cancel" has the summary CANCEL, any other one no entries.
    baseline: the baseline report (default: the chains LOCAL and THROUGH_ORDER, made by this version
    of the tool). stale: services with a log of an earlier run next to the report. logs: a dict that
    gets the logs next to the report after the run. -> (exit code, report, stdout)"""
    with tempfile.TemporaryDirectory() as tmp:
        for svc in stale:
            os.makedirs(os.path.join(tmp, incremental.LOGS), exist_ok=True)
            open(os.path.join(tmp, incremental.LOGS, f'{svc}.log'), 'w').close()
        model = os.path.join(tmp, 'channels.json')
        with open(model, 'w', encoding='utf-8') as f:
            json.dump(MODEL, f)
        baseline_path = os.path.join(tmp, 'baseline.json')
        with open(baseline_path, 'w', encoding='utf-8') as f:
            json.dump({'tool': TOOL, 'chains': [LOCAL, THROUGH_ORDER]} if baseline is None else baseline, f)
        out = os.path.join(tmp, 'report.json')
        cfg = {'notes': [], 'services': [{'name': 'cancel'}, {'name': 'order'}],
               'gate': {'baseline': None, 'fail_on': 'none'},
               'toolchain': {'micans_jar': 'micans.jar', 'java_home': 'jdk'}}

        def analyse(svc, rkey, flows, base, discovery):
            if svc in failing:
                os.makedirs(os.path.join(tmp, svc), exist_ok=True)
                with open(os.path.join(tmp, svc, 'run.log'), 'w', encoding='utf-8') as f:
                    f.write(log)
                raise incremental.ServiceFailed('analysis failed', os.path.join(tmp, svc, 'run.log'))
            open(flows, 'w').close()

        def summarize(svc, rkey, flows, model_path, summary, base, discovery):
            with open(summary, 'w', encoding='utf-8') as f:
                json.dump(CANCEL if svc == 'cancel' else {'service': svc, 'droppedLibrarySinks': 0, 'entries': []},
                          f)

        patches = [
            mock.patch.object(incremental, 'WORK', tmp),
            mock.patch.object(incremental, 'CACHE', os.path.join(tmp, 'cache')),
            mock.patch.object(incremental.vkr_config, 'load', return_value=cfg),
            mock.patch.object(incremental.vkr_prepare, 'module'),
            mock.patch.object(incremental.vkr_prepare, 'base_config', return_value=('base.yml', 'disc.json')),
            mock.patch.object(incremental.vkr_prepare, 'tool_env', return_value=dict(os.environ)),
            mock.patch.object(incremental, 'compile_launcher'),
            mock.patch.object(incremental, 'tool_key', return_value=TOOL),
            mock.patch.object(incremental, 'run_key', side_effect=lambda svc, b, d: (svc * 16)[:16]),
            mock.patch.object(incremental, 'summary_key', return_value='s' * 16),
            mock.patch.object(incremental, 'analyse', side_effect=analyse),
            mock.patch.object(incremental, 'summarize', side_effect=summarize),
            mock.patch.object(sys, 'argv', ['incremental.py', '--model', model, '--baseline', baseline_path,
                                            '--out', out, *args]),
        ]
        code, stdout = 0, io.StringIO()
        with contextlib.ExitStack() as stack:
            for p in patches:
                stack.enter_context(p)
            stack.enter_context(contextlib.redirect_stdout(stdout))
            try:
                incremental.main()
            except SystemExit as e:
                code = e.code
        if logs is not None and os.path.isdir(os.path.join(tmp, incremental.LOGS)):
            for name in os.listdir(os.path.join(tmp, incremental.LOGS)):
                with open(os.path.join(tmp, incremental.LOGS, name), encoding='utf-8') as f:
                    logs[name] = f.read()
        if not os.path.isfile(out):  # the run stopped before its report
            return code, None, stdout.getvalue()
        with open(out, encoding='utf-8') as f:
            return code, json.load(f), stdout.getvalue()


class FailedServiceTest(unittest.TestCase):

    def run_main(self, *args):
        return run(*args)

    def test_run_goes_on_and_reports_the_failed_service(self):
        code, report, stdout = self.run_main('--no-gate')
        self.assertEqual(code, 0)
        self.assertEqual(report['failed'], ['order'])
        self.assertEqual(report['services']['order']['failed'], 'analysis failed')
        self.assertFalse(report['services']['cancel']['runCached'])
        self.assertIn(LOCAL, report['chains'])
        self.assertEqual(report['removed'], [])
        self.assertEqual(report['unchecked'], [THROUGH_ORDER])
        self.assertIn('1 of 2 services FAILED', stdout)

    def test_gate_fails_an_incomplete_run(self):
        code, _, _ = self.run_main('--gate')
        self.assertEqual(code, 2)

    def test_failed_services_in_matches_whole_service_names(self):
        self.assertEqual(incremental.failed_services_in(THROUGH_ORDER, ['order', 'cancel']), ['cancel', 'order'])
        self.assertEqual(incremental.failed_services_in(THROUGH_ORDER, ['der']), [])
        self.assertEqual(incremental.failed_services_in('lis:order:q <x>  CWE-89 @ A#b:1', ['order']), ['order'])


class ServicesSubsetTest(unittest.TestCase):
    """With --services, the baseline chains through the other services were not analysed: they are
    unchecked, not removed."""

    def test_chains_of_services_outside_the_subset_are_unchecked(self):
        servlet = 'web.LegacyServlet#doPost <getParameter>  CWE-89 @ LegacyServlet#doPost:25'
        baseline = {'tool': TOOL, 'chains': [LOCAL, THROUGH_ORDER, servlet]}
        code, report, stdout = run('--no-gate', '--services', 'cancel', baseline=baseline, failing=())
        self.assertEqual(code, 0)
        self.assertEqual(report['removed'], [])
        self.assertEqual(report['removedFindings'], [])
        self.assertEqual(sorted(report['unchecked']), sorted([THROUGH_ORDER, servlet]))
        self.assertIn('0 removed findings', stdout)

    def test_a_chain_of_the_subset_that_is_gone_is_removed(self):
        gone = 'ep:cancel:GET /old <0>  CWE-117 @ CancelController#old:9'
        _, report, _ = run('--no-gate', '--services', 'cancel', baseline={'tool': TOOL, 'chains': [LOCAL, gone]},
                           failing=())
        self.assertEqual(report['removed'], [gone])
        self.assertEqual(report['unchecked'], [])

    def test_all_services_named_is_no_subset(self):
        servlet = 'web.LegacyServlet#doPost <getParameter>  CWE-89 @ LegacyServlet#doPost:25'
        _, report, _ = run('--no-gate', '--services', 'cancel,order', failing=(),
                           baseline={'tool': TOOL, 'chains': [LOCAL, servlet]})
        self.assertEqual(report['removed'], [servlet])


class ToolErrorTest(unittest.TestCase):
    """A tool or configuration error exits 3: 1 means new findings and 2 a failed service."""

    def test_a_crash_exits_3_not_1(self):
        with mock.patch.object(incremental, 'run', side_effect=RuntimeError('boom')), \
                contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as e:
                incremental.main()
        self.assertEqual(e.exception.code, 3)

    def test_a_failed_composition_exits_3(self):
        with mock.patch.object(incremental.subprocess, 'run',
                               side_effect=incremental.subprocess.CalledProcessError(1, 'summarize.py')), \
                contextlib.redirect_stderr(io.StringIO()):
            code, report, _ = run('--no-gate', failing=())
        self.assertEqual((code, report), (3, None))

    def test_a_configuration_error_exits_3(self):
        with mock.patch.object(incremental.vkr_config, 'load', side_effect=incremental.vkr_config.ConfigError('bad')), \
                mock.patch.object(sys, 'argv', ['incremental.py']), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as e:
                incremental.main()
        self.assertEqual(e.exception.code, 3)

    def test_a_missing_channel_extractor_exits_3(self):
        with mock.patch.object(incremental, 'EXTRACTOR_JAR', os.path.join('no', 'such.jar')), \
                contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as e:
                incremental.extract_model('channels.json')
        self.assertEqual(e.exception.code, 3)

    def test_a_bad_argument_exits_3_not_2(self):
        with mock.patch.object(sys, 'argv', ['incremental.py', '--no-such-option']), \
                contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as e:
                incremental.main()
        self.assertEqual(e.exception.code, 3)


class PruneCacheTest(unittest.TestCase):

    def test_keeps_the_newest_runs_and_summaries_with_this_one(self):
        with tempfile.TemporaryDirectory() as svc_dir:
            runs = []
            for i in range(4):
                run_dir = os.path.join(svc_dir, f'run{i}')
                os.makedirs(run_dir)
                os.utime(run_dir, (1000 + i, 1000 + i))
                runs.append(run_dir)
            used = runs[0]  # the oldest run, used again by this one
            for i in range(3):
                path = os.path.join(used, f'summary-{i}.json')
                open(path, 'w').close()
                os.utime(path, (1000 + i, 1000 + i))
            open(os.path.join(used, 'flows.txt'), 'w').close()
            incremental.prune_cache(svc_dir, used, os.path.join(used, 'summary-0.json'), keep=2)
            self.assertEqual(sorted(os.listdir(svc_dir)), ['run0', 'run3'])
            self.assertEqual(sorted(os.listdir(used)), ['flows.txt', 'summary-0.json', 'summary-2.json'])

    def test_a_run_prunes_the_cache_of_its_services(self):
        with mock.patch.object(incremental, 'prune_cache') as prune:
            run('--no-gate')
        self.assertEqual([os.path.basename(c.args[0]) for c in prune.call_args_list], ['cancel'])


if __name__ == '__main__':
    unittest.main()
