#!/usr/bin/env python3
"""Gradle 테스트 결과 XML을 'class<TAB>test<TAB>status' 목록으로 만들고, 두 목록을 비교한다.
  inventory.py <results-dir>                 목록은 stdout, 요약은 stderr
  inventory.py --compare <base.tsv> <now.tsv>
"""
import sys, glob, xml.etree.ElementTree as ET

def load(path):
    rows = {}
    for line in open(path, encoding="utf-8"):
        if not line.strip():
            continue
        c, t, s = line.rstrip("\n").split("\t")
        rows[(c, t)] = s
    return rows

if len(sys.argv) > 1 and sys.argv[1] == "--compare":
    base, now = load(sys.argv[2]), load(sys.argv[3])
    bad = False
    for k in sorted(base.keys() - now.keys()):
        print("REGRESSION missing (removed or renamed): %s.%s" % k); bad = True
    for k in sorted(now.keys() & base.keys()):
        if base[k] == "pass" and now[k] != "pass":
            print("REGRESSION %s -> %s: %s.%s" % (base[k], now[k], *k)); bad = True
    for k in sorted(now.keys() - base.keys()):
        print("new test: %s.%s [%s]" % (*k, now[k]))
    sk = lambda d: sum(1 for v in d.values() if v == "skip")
    print("tests base=%d now=%d, skipped base=%d now=%d" % (len(base), len(now), sk(base), sk(now)))
    if sk(now) > sk(base):
        print("REGRESSION more skipped tests than baseline"); bad = True
    print("COMPARE FAIL" if bad else "COMPARE OK")
    sys.exit(1 if bad else 0)

total = fail = skip = 0
for f in sorted(glob.glob(sys.argv[1] + "/TEST-*.xml")):
    for tc in ET.parse(f).getroot().iter("testcase"):
        status = "pass"
        if tc.find("failure") is not None or tc.find("error") is not None: status = "fail"
        elif tc.find("skipped") is not None: status = "skip"
        total += 1; fail += status == "fail"; skip += status == "skip"
        print("%s\t%s\t%s" % (tc.get("classname"), tc.get("name"), status))
print("tests=%d failed=%d skipped=%d" % (total, fail, skip), file=sys.stderr)
