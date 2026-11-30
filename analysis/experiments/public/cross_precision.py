"""Precision of the cross-service findings of a vkr-taint report, from labels keyed by finding key.

usage: python -I cross_precision.py <vkr-taint-report.json> <labels.json> [--csv <out.csv>]
A finding is cross-service when one of its chains passes through two services; only those chains
are counted. labels.json: {"rule": ..., "source": <commit>, "labels": {<key>: {"label": "TP"|"FP",
"class": <FP class>, "why": ...}}}, e.g. results/train-ticket-cross-labels.json. Findings without a
label are listed and the script exits 1: label them first.
"""
import argparse
import collections
import csv
import json
import re
import sys

SINK = re.compile(r'CWE-\d+ @ [\w$]+#[\w$<>]+:\d+$')
NODE = re.compile(r'\w+:([^:\s]+):')
HOP = re.compile(r'  --(HTTP|AMQP|DB) (.*?)-->  ')


def services(chain):
    """The services a chain passes through, in order (a DB hop back into the same service is one)."""
    out = []
    for node in HOP.split(chain[:SINK.search(chain).start()])[0::3]:
        m = NODE.match(node)
        if m and (not out or out[-1] != m.group(1)):
            out.append(m.group(1))
    return out


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    ap = argparse.ArgumentParser()
    ap.add_argument('report')
    ap.add_argument('labels')
    ap.add_argument('--csv')
    a = ap.parse_args()
    report = json.load(open(a.report, encoding='utf-8'))
    labels = json.load(open(a.labels, encoding='utf-8'))['labels']
    cross = sorted(({'key': f['key'], 'chains': [c for c in f['chains'] if len(services(c)) > 1]}
                    for f in report['findings']), key=lambda f: f['key'])
    cross = [f for f in cross if f['chains']]
    missing = [f['key'] for f in cross if f['key'] not in labels]
    for k in missing:
        print(f'unlabelled: {k}')
    if missing:
        sys.exit(1)
    tp = [f for f in cross if labels[f['key']]['label'] == 'TP']
    chains = sum(len(f['chains']) for f in cross)
    tp_chains = sum(len(f['chains']) for f in tp)
    print(f"findings {len(report['findings'])}, across services {len(cross)}")
    print(f'findings: {len(tp)}/{len(cross)} TP = {len(tp) / len(cross):.1%}')
    print(f'chains:   {tp_chains}/{chains} TP = {tp_chains / chains:.1%}')
    by = collections.defaultdict(lambda: [0, 0])
    for f in cross:
        lab = labels[f['key']]
        if lab['label'] == 'FP':
            by[lab['class']][0] += 1
            by[lab['class']][1] += len(f['chains'])
    for k, (n, c) in sorted(by.items(), key=lambda x: (-x[1][0], x[0])):
        print(f'  FP {k}: {n} findings, {c} chains')
    if a.csv:
        with open(a.csv, 'w', newline='', encoding='utf-8') as out:
            w = csv.writer(out)
            w.writerow(['key', 'label', 'class', 'chains'])
            for f in cross:
                lab = labels[f['key']]
                w.writerow([f['key'], lab['label'], lab['class'] or '', len(f['chains'])])


if __name__ == '__main__':
    main()
