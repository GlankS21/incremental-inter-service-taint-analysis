"""End-to-end test of the call-site models of the launcher plugins: analyses the servlets of
fixtures/call-sites with vkr-taint (a real Micans run, about a minute) and compares the chains with
the expected ones.

- ContainerTaint's callbacks: JdkTaintBarrier keeps taint out of the JDK bodies of forEach, removeIf
  and computeIfAbsent, so the elements reach a lambda's parameter, and what a lambda returns reaches
  the call's result, only through ContainerTaint. ForEachClean: a list of constants next to a tainted
  one is not reported.
- FormatArgsTaint: String.format and MessageFormat.format pass the taint of their arguments, in the
  caller's context. FormatMixed: the constant formats of a method with tainted ones are not reported.
  FormatHelper: a helper that formats its parameter, called with a constant, is not reported although
  FormatHelperTainted calls it with a request parameter (the varargs array of the helper is one object
  for both callers under 1-call, and the '1[*]' transfer read it).
- Direct is the control.

Works where the tool works (JAVA_HOME, VKR_MICANS_JAR, python3, sh, unzip); CI runs it in the image:
    docker run --rm --entrypoint python3 vkr-taint:action -I /opt/vkr/taint/launcher/test/call_sites_test.py
"""
import glob
import json
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ANALYSIS = os.path.normpath(os.path.join(HERE, os.pardir, os.pardir, os.pardir))  # analysis/
FIXTURE = os.path.join(HERE, 'fixtures', 'call-sites')
STUBS = os.path.join(ANALYSIS, 'taint', 'servlet-stubs')
EXPECTED = {
    'cb.Direct#doGet <getParameter>  CWE-78 @ Direct#doGet:6',
    'cb.ForEachList#doGet <getParameter>  CWE-78 @ ForEachList#run:13',
    'cb.MapForEach#doGet <getParameter>  CWE-78 @ MapForEach#runValue:13',
    'cb.RemoveIf#doGet <getParameter>  CWE-78 @ RemoveIf#check:13',
    'cb.ComputeIfAbsent#lambda$doGet$0 <getParameter>  CWE-78 @ ComputeIfAbsent#doGet:10',
    'cb.FormatMixed#doGet <getParameter>  CWE-78 @ FormatMixed#doGet:10',
    'cb.FormatMixed#doGet <getParameter>  CWE-78 @ FormatMixed#doGet:14',
    'cb.FormatHelperTainted#doGet <getParameter>  CWE-78 @ FormatHelperTainted#doGet:6',
}
CONFIG = """version: 1
project:
  root: {root}
  gateway-config: auto
services: auto
shared: auto
taint:
  sinks: [cwe-78]
  sources: auto
  discovery: annotations
analysis:
  context: 1-call
  heap: ${{VKR_HEAP:-4g}}
  world-cache: off
toolchain:
  java-home: ${{JAVA_HOME}}
  micans-jar: ${{VKR_MICANS_JAR:-${{MICANS_JAR}}}}
gate:
  fail-on: none
"""


def javac(*args):
    subprocess.run([os.path.join(os.environ['JAVA_HOME'], 'bin', 'javac'), '-nowarn', *args], check=True)


def main():
    if not os.environ.get('JAVA_HOME') or not (os.environ.get('VKR_MICANS_JAR') or os.environ.get('MICANS_JAR')):
        sys.exit('set JAVA_HOME and VKR_MICANS_JAR (or MICANS_JAR)')
    with tempfile.TemporaryDirectory() as tmp:
        project = os.path.join(tmp, 'call-sites')
        shutil.copytree(FIXTURE, project)
        stubs = os.path.join(tmp, 'stubs')
        javac('--release', '11', '-d', stubs, *glob.glob(os.path.join(STUBS, '**', '*.java'), recursive=True))
        classes = os.path.join(project, 'target', 'classes')
        javac('--release', '11', '-g', '-cp', stubs, '-d', classes,
              *glob.glob(os.path.join(project, 'src', 'main', 'java', '**', '*.java'), recursive=True))
        with zipfile.ZipFile(os.path.join(project, 'target', 'call-sites.war'), 'w') as war:
            for path in glob.glob(os.path.join(classes, '**', '*.class'), recursive=True):
                war.write(path, 'WEB-INF/classes/' + os.path.relpath(path, classes).replace(os.sep, '/'))
        config = os.path.join(tmp, 'vkr-taint.yml')
        with open(config, 'w', encoding='utf-8') as f:
            f.write(CONFIG.format(root=json.dumps(project.replace(os.sep, '/'))))
        out = os.path.join(tmp, 'out')
        env = dict(os.environ, VKR_WORK=os.path.join(tmp, 'work'))
        run = subprocess.run(['sh', os.path.join(ANALYSIS, 'vkr-taint'), project, '--config', config,
                              '--build', 'none', '--no-gate', '--out', out], env=env,
                             capture_output=True, text=True, encoding='utf-8', errors='replace')
        if run.returncode:
            print(run.stdout[-4000:], run.stderr[-4000:], sep='\n')
            sys.exit(f'vkr-taint exited {run.returncode}')
        with open(os.path.join(out, 'vkr-taint-report.json'), encoding='utf-8') as f:
            chains = set(json.load(f)['chains'])
    missing, extra = sorted(EXPECTED - chains), sorted(chains - EXPECTED)
    for c in missing:
        print('MISSING', c)
    for c in extra:
        print('UNEXPECTED', c)
    print(f'call sites: {len(chains & EXPECTED)} of {len(EXPECTED)} expected chains, {len(extra)} unexpected')
    sys.exit(1 if missing or extra else 0)


if __name__ == '__main__':
    main()
