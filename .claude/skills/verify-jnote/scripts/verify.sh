#!/usr/bin/env bash
# JNote 검증 하니스. 사용법은 SKILL.md 참고.
#   verify.sh doctor            읽기 전용 점검
#   verify.sh guards            정적 가드(시작 작업, 의존성, 네트워크, 번들 키)
#   verify.sh test              ./gradlew test + 테스트 목록 저장
#   verify.sh perf              JNOTE_PERF=1로 성능 측정 테스트만 실행
#   verify.sh package           buildPlugin + zip 내용 확인
#   verify.sh baseline          리팩토링 전 기준선 저장(guards + test)
#   verify.sh compare           기준선과 현재 비교(guards + test + 목록 diff)
#   verify.sh all               guards + test + package
# 증거는 .claude/verify-evidence/<시각>/ 에 남고 정리 단계가 지우지 않는다.
set -u
ROOT="$(cd "$(dirname "$0")/../../../.." && pwd)"
SKILL="$ROOT/.claude/skills/verify-jnote"
EVROOT="$ROOT/.claude/verify-evidence"
cd "$ROOT" || exit 2
mkdir -p "$EVROOT"; [ -f "$EVROOT/.gitignore" ] || echo '*' > "$EVROOT/.gitignore"
EV="${VERIFY_EV:-$EVROOT/$(date +%Y%m%d-%H%M%S)}"; mkdir -p "$EV"
REALDB="$HOME/.jnote/jnote.db"
fail=0

realdb_sig() { [ -f "$REALDB" ] && shasum "$REALDB" | cut -d' ' -f1 || echo none; }
note() { echo "== $*" | tee -a "$EV/summary.txt"; }

cmd_doctor() {
  note doctor
  { java -version 2>&1 | head -1
    echo "branch: $(git rev-parse --abbrev-ref HEAD)  head: $(git rev-parse --short HEAD)"
    echo "dirty files: $(git status --porcelain | wc -l | tr -d ' ')"
    echo "pluginVersion: $(grep '^pluginVersion' gradle.properties)"
    echo "platformVersion: $(grep '^platformVersion' gradle.properties)"
    echo "running gradle daemons: $(pgrep -f GradleDaemon | wc -l | tr -d ' ')"
    echo "real DB signature: $(realdb_sig)"
    [ -x ./gradlew ] && echo "gradlew: ok" || { echo "gradlew: MISSING"; fail=1; }
  } | tee -a "$EV/summary.txt"
}

cmd_guards() {
  note guards
  local g=0
  # 1. 시작 작업 금지 (intent.md 2-1)
  if grep -rnE 'postStartupActivity|<applicationListeners|<projectListeners|ProjectActivity|AppLifecycleListener|StartupActivity' src/main; then
    echo "FAIL startup work found"; g=1; else echo "ok  no startup work"; fi
  # 2. 의존성은 sqlite-jdbc 하나 (intent.md 2-4)
  local deps; deps=$(grep -E '^\s*(implementation|api|runtimeOnly)\(' build.gradle.kts)
  echo "$deps"
  if [ "$(echo "$deps" | grep -vc 'org.xerial:sqlite-jdbc')" != 0 ]; then echo "FAIL extra dependency"; g=1; else echo "ok  only sqlite-jdbc"; fi
  # 3. 네트워크 호출 없음
  if grep -rnE 'java\.net\.http|HttpURLConnection|openConnection\(|HttpRequests|java\.net\.Socket' src/main; then
    echo "FAIL network API found"; g=1; else echo "ok  no network API"; fi
  # 4. 번들 영어/한국어 키 일치
  local en ko
  en=$(grep -E '^[A-Za-z0-9_.-]+=' src/main/resources/messages/JNoteBundle.properties | cut -d= -f1 | sort)
  ko=$(grep -E '^[A-Za-z0-9_.-]+=' src/main/resources/messages/JNoteBundle_ko.properties | cut -d= -f1 | sort)
  if [ "$en" = "$ko" ]; then echo "ok  bundle keys match ($(echo "$en" | wc -l | tr -d ' '))"; else
    echo "FAIL bundle keys differ"; diff <(echo "$en") <(echo "$ko") | head -20; g=1; fi
  # 5. 마이그레이션 SQL이 있으면 user_version이 맞아야 한다 (참고 출력)
  grep -n 'user_version\|LATEST\|VERSION' src/main/kotlin/io/github/driflux/jnote/db/Migrations.kt | head -5
  [ $g = 0 ] && note "guards PASS" || { note "guards FAIL"; fail=1; }
}

cmd_test() {
  note test
  local before; before=$(realdb_sig)
  # 리팩토링 검증은 캐시된 결과를 믿지 않는다: 빌드 캐시가 켜져 있어 cleanTest만으로는 FROM-CACHE가 된다. --rerun으로 항상 실제 실행
  ./gradlew test --rerun --console=plain > "$EV/gradle-test.log" 2>&1; local rc=$?
  tail -5 "$EV/gradle-test.log"
  python3 -I "$SKILL/scripts/inventory.py" build/test-results/test > "$EV/tests.tsv" 2> "$EV/tests.summary"
  cat "$EV/tests.summary" | tee -a "$EV/summary.txt"
  local after; after=$(realdb_sig)
  if [ "$before" = "$after" ]; then note "real ~/.jnote DB untouched"; else note "FAIL real ~/.jnote DB changed during tests"; fail=1; fi
  [ $rc = 0 ] && note "test PASS" || { note "test FAIL (see $EV/gradle-test.log)"; fail=1; }
}

cmd_perf() {
  note perf
  # 환경변수는 gradle 입력이 아니므로 --rerun으로 캐시를 끊는다
  JNOTE_PERF=1 ./gradlew test --rerun --console=plain -i \
    --tests '*RelocationBenchmarkTest*' --tests '*NoteLineMarkerPassCostTest*' \
    --tests '*GutterHoverCostTest*' --tests '*SnippetViewerTest*' \
    --tests '*OpenValidationCostTest*' --tests '*NoteListBenchmarkTest*' > "$EV/gradle-perf.log" 2>&1; local rc=$?
  grep 'JNOTE-PERF' "$EV/gradle-perf.log" > "$EV/perf.txt"
  echo "JNOTE-PERF lines: $(wc -l < "$EV/perf.txt" | tr -d ' ')" | tee -a "$EV/summary.txt"
  head -40 "$EV/perf.txt"
  [ $rc = 0 ] && [ -s "$EV/perf.txt" ] && note "perf RAN (비교는 사람이 기준선 perf.txt와 한다)" || { note "perf FAIL"; fail=1; }
}

cmd_package() {
  note package
  ./gradlew buildPlugin verifyPluginProjectConfiguration --console=plain > "$EV/gradle-package.log" 2>&1; local rc=$?
  tail -3 "$EV/gradle-package.log"
  local zip; zip=$(ls -t build/distributions/*.zip 2>/dev/null | head -1)
  if [ -n "$zip" ]; then unzip -l "$zip" | tee "$EV/zip-contents.txt" | tail -8; cp "$zip" "$EV/" ; fi
  [ $rc = 0 ] && [ -n "$zip" ] && note "package PASS" || { note "package FAIL"; fail=1; }
}

cmd_baseline() {
  VERIFY_EV="$EVROOT/baseline"; EV="$VERIFY_EV"; rm -rf "$EV"; mkdir -p "$EV"
  cmd_guards; cmd_test
  note "baseline saved: $EV (git $(git rev-parse --short HEAD))"
  git rev-parse HEAD > "$EV/git-head.txt"
}

cmd_compare() {
  [ -f "$EVROOT/baseline/tests.tsv" ] || { echo "baseline 없음: 먼저 verify.sh baseline"; exit 2; }
  cmd_guards; cmd_test
  note compare
  python3 -I "$SKILL/scripts/inventory.py" --compare "$EVROOT/baseline/tests.tsv" "$EV/tests.tsv" | tee "$EV/compare.txt" | tee -a "$EV/summary.txt"
  grep -q '^REGRESSION' "$EV/compare.txt" && fail=1
}

case "${1:-}" in
  doctor) cmd_doctor ;;
  guards) cmd_guards ;;
  test) cmd_test ;;
  perf) cmd_perf ;;
  package) cmd_package ;;
  baseline) cmd_baseline ;;
  compare) cmd_compare ;;
  all) cmd_guards; cmd_test; cmd_package ;;
  *) sed -n 2,12p "$0"; exit 2 ;;
esac
echo "evidence: $EV"
[ $fail = 0 ] && echo "RESULT: PASS" || echo "RESULT: FAIL"
exit $fail
