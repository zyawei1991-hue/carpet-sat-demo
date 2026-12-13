#!/usr/bin/env bash
# 0ca 本机一条命令出包流水线（P2 CI/CD · owner 12-13 拍板 A 方案）
#
# 用法：
#   tools/release_pipeline.sh                    # 闸门 → 签名出包 → 自动校验 → releases/<版本>/ 归档
#                                                # 任一步红：发**脱敏**失败通知到飞书群，退出码 1
#   tools/release_pipeline.sh --sample-notify    # 静态样例文案（不构建、不发送）
#   tools/release_pipeline.sh --selftest         # 用假失败实测"失败通知"的脱敏（不构建、不发送）
#   RELEASE_NOTIFY=0 tools/release_pipeline.sh   # 失败也不发通知（照样落 notify 文件）
#
# 边界（owner 12-13 定的，这条脚本不许越）：
#   · 签名规则一个字不改：keystore / local.properties 只在本机，材料不出机、不进任何第三方
#   · 台账写入不进脚本（写表要防重 + 人确认）
#   · 投递三件套（text / notes / apk）仍手动发
#   · 不加 GitHub Actions（B 方案没批）
#
# 失败通知脱敏口径（1.29.67 踩过的坑：JUnit 会把 expected/actual 原样写进 test-results）：
#   只带 用例全名 + 异常类名 + gradle 任务行，**不带** failure message、不带断言值、不带堆栈。

set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1

LARK_BIN="${LARK_BIN:-C:/Users/Administrator/.qoder-cn/plugins/cache/qoder-marketplace/lark/0.1.1/bin/lark-cli}"
CHAT_ID="${RELEASE_CHAT_ID:-oc_30ee806c7d5d31a28953948bc821053b}"
# .59–.68 逐字符同值；对不上一律当失败（覆盖安装口径就挂在这条上）
EXPECTED_CERT="9d58de617ee60c3a73446dca961b07a6da0eeab74b888c250cdd3c798a2a7068"
GATE_TASKS=":core:test :app:testDebugUnitTest :app:assembleDebug :app:verifyBackupPolicy :app:verifyCleartextPolicy :app:verifyApkAndroidCompat :app:verifyKeystorePolicy"
PKG_TASKS=":app:verifyReleaseSigning :app:packageDemoApk"

# ---- 两个只读小工具（按 XML 实数/节点取值，不信 stdout）----
scan_counts() {  # scan_counts <root>...  → "total fail err skip"
node - "$@" <<'NODE'
const fs = require('fs'), path = require('path');
let t = 0, f = 0, e = 0, s = 0;
function walk(d) {
  if (!fs.existsSync(d)) return;
  for (const n of fs.readdirSync(d)) {
    const p = path.join(d, n), st = fs.statSync(p);
    if (st.isDirectory()) walk(p);
    else if (n.startsWith('TEST-') && n.endsWith('.xml')) {
      const x = fs.readFileSync(p, 'utf8');
      const a = k => { const m = x.match(new RegExp(k + '="(\\d+)"')); return m ? +m[1] : 0; };
      t += a('tests'); f += a('failures'); e += a('errors'); s += a('skipped');
    }
  }
}
for (const r of process.argv.slice(2)) walk(r);
console.log(t + ' ' + f + ' ' + e + ' ' + s);
NODE
}

scan_failed_cases() {  # scan_failed_cases <root>...  → "class#name — 异常类"（不取 message）
node - "$@" <<'NODE'
const fs = require('fs'), path = require('path');
const out = [];
function walk(d) {
  if (!fs.existsSync(d)) return;
  for (const n of fs.readdirSync(d)) {
    const p = path.join(d, n), st = fs.statSync(p);
    if (st.isDirectory()) walk(p);
    else if (n.startsWith('TEST-') && n.endsWith('.xml')) {
      const x = fs.readFileSync(p, 'utf8');
      for (const b of x.matchAll(/<testcase\b([^>]*)>([\s\S]*?)<\/testcase>/g)) {
        const attrs = b[1], body = b[2] || '';
        const fm = body.match(/<(failure|error)\b([^>]*)>/);
        if (!fm) continue;
        const g = k => { const m = attrs.match(new RegExp(k + '="([^"]*)"')); return m ? m[1] : '?'; };
        const tm = fm[2].match(/type="([^"]*)"/);
        out.push('  ' + g('classname') + '#' + g('name') + ' — ' + (tm ? tm[1] : 'unknown'));
      }
    }
  }
}
for (const r of process.argv.slice(2)) walk(r);
console.log(out.length ? out.join('\n') : '  （XML 里没扫到 failure 节点，红在闸门外或 XML 未生成）');
NODE
}

compose_notify() {  # compose_notify <out-file> <version> <code> <stage> <reasons> <cases>
cat > "$1" <<EOF
出包流水线失败：$2（versionCode $3）
阶段：$4
原因（脱敏）：
$5
红的用例（只给名字和异常类，不给断言值——真值可能含密钥）：
$6
完整日志留在本机 releases/$2/gate.log 与 pkg.log（含敏感断言的部分不外发）。
EOF
}

# ---- --sample-notify：静态样例（给 owner 看通知长相） ----
if [ "${1:-}" = "--sample-notify" ]; then
    mkdir -p releases
    cat > releases/notify-sample-failure.txt <<'EOF'
【样例 · 未发送】出包流水线失败通知（这就是失败时会发进群的那条的样子）

出包流水线失败：1.29.99（versionCode 129990）
阶段：闸门
原因（脱敏）：
  · gradle-gate-not-successful rc=1
  · test-failures fail=2 err=0

红的用例（只给名字和异常类，不给断言值——真值可能含密钥）：
  com.carpet.satdemo.app.VehicleManualReadingTest#persistenceAcrossRebuild — java.lang.AssertionError
  com.carpet.satdemo.app.ui.MaintCardRenderTest#manualReadingRetagsTheRow — java.lang.AssertionError

完整日志留在本机 releases/1.29.99/gate.log 与 pkg.log（含敏感断言的部分不外发）。
EOF
    echo "SAMPLE-WRITTEN: releases/notify-sample-failure.txt"
    echo "(not sent; no build ran)"
    exit 0
fi

# ---- --selftest：用假失败实测脱敏（断言值不许出现在通知里） ----
if [ "${1:-}" = "--selftest" ]; then
    ST=releases/_selftest
    mkdir -p "$ST"
    cat > "$ST/TEST-fake.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="com.carpet.satdemo.app.FakeSelfTest" tests="2" skipped="0" failures="1" errors="0">
  <testcase name="boom" classname="com.carpet.satdemo.app.FakeSelfTest"><failure message="expected SECRET=shhh-do-not-leak but was OTHER=also-secret" type="java.lang.AssertionError">stack</failure></testcase>
  <testcase name="fine" classname="com.carpet.satdemo.app.FakeSelfTest"/>
</testsuite>
EOF
    CASES="$(scan_failed_cases "$ST")"
    compose_notify "$ST/notify-selftest.txt" "0.0.0-selftest" "0" "selftest" "  · selftest-forced-failure" "$CASES"
    OK=1
    grep -q 'com.carpet.satdemo.app.FakeSelfTest#boom — java.lang.AssertionError' "$ST/notify-selftest.txt" || { echo "SELFTEST FAIL: case line missing"; OK=0; }
    grep -q 'shhh-do-not-leak' "$ST/notify-selftest.txt" && { echo "SELFTEST FAIL: assertion value leaked into notify"; OK=0; }
    grep -q 'also-secret' "$ST/notify-selftest.txt" && { echo "SELFTEST FAIL: assertion value leaked into notify"; OK=0; }
    [ "$OK" = "1" ] && echo "SELFTEST OK: 通知只含 class#name + 异常类，断言值未泄露 → $ST/notify-selftest.txt"
    exit $((1 - OK))
fi

# ---- 环境（每个新 shell 都要重新 source，见 ~/sdk/env.sh） ----
# shellcheck disable=SC1091
source "$HOME/sdk/env.sh" || { echo "FAIL stage=env reason=sdk-env-missing"; exit 1; }
export MSYS_NO_PATHCONV=1

VERSION="$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' apps/android/build.gradle.kts | head -1)"
VERSION_CODE="$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' apps/android/build.gradle.kts | head -1)"
REL="releases/$VERSION"
mkdir -p "$REL"

FAIL_STAGE=""
FAIL_REASONS=""

fail() {  # fail <stage> <ascii-reason>
    FAIL_STAGE="$1"
    FAIL_REASONS="${FAIL_REASONS}  · $2
"
}

# ---- 出包前校验 ----
[ -n "$VERSION" ] || fail precheck "versionName-unparsed"
[ -n "$VERSION_CODE" ] || fail precheck "versionCode-unparsed"
[ -x ./gradlew ] || fail precheck "gradlew-missing"
git rev-parse HEAD > "$REL/git-head.txt" 2>/dev/null || fail precheck "git-head-unreadable"
git rev-parse --abbrev-ref HEAD > "$REL/git-branch.txt" 2>/dev/null

if [ -n "$FAIL_STAGE" ]; then
    echo "RESULT: FAIL stage=$FAIL_STAGE"
    exit 1
fi

echo "RUN version=$VERSION code=$VERSION_CODE rel=$REL"

# ---- 段 1：闸门（先清 test-results，保证计数是本次实跑的）----
rm -rf core/build/test-results apps/android/build/test-results/testDebugUnitTest
./gradlew $GATE_TASKS --console=plain > "$REL/gate.log" 2>&1
GATE_RC=$?
grep -q "BUILD SUCCESSFUL" "$REL/gate.log" || fail gate "gradle-gate-not-successful rc=$GATE_RC"

read -r TOT FAILN ERRN SKIPN <<<"$(scan_counts core/build/test-results apps/android/build/test-results/testDebugUnitTest)"
echo "tests=$TOT fail=$FAILN err=$ERRN skip=$SKIPN" > "$REL/counts.txt"
# 例数（按 XML 实数，不信 stdout）。测试被 build cache 命中时，XML 是缓存恢复的——
# 计数一样准，但"这轮真跑了没有"要如实记一笔，别让人误以为每次都重跑。
TEST_EXEC="real"
grep -qa '^> Task :core:test FROM-CACHE' "$REL/gate.log" && TEST_EXEC="core=from-cache"
grep -qa '^> Task :app:testDebugUnitTest FROM-CACHE' "$REL/gate.log" && TEST_EXEC="$TEST_EXEC app=from-cache"
echo "tests_exec=$TEST_EXEC" >> "$REL/counts.txt"
[ "$FAILN" = "0" ] && [ "$ERRN" = "0" ] || fail gate "test-failures fail=$FAILN err=$ERRN"
[ "$TOT" -gt 0 ] || fail gate "no-test-xml-found"

# ---- 段 2：签名出包（闸门没绿不进来）----
if [ -z "$FAIL_STAGE" ]; then
    ./gradlew $PKG_TASKS --console=plain > "$REL/pkg.log" 2>&1
    PKG_RC=$?
    grep -q "BUILD SUCCESSFUL" "$REL/pkg.log" || fail pkg "gradle-pkg-not-successful rc=$PKG_RC"
fi

# ---- 出包后校验：包 / MD5 对账 / 版本回读 / 签名指纹 ----
APK="dist/carpet-sat-demo-$VERSION.apk"
if [ -z "$FAIL_STAGE" ]; then
    [ -f "$APK" ] || fail verify "apk-missing $APK"
fi

MD5_SUM=""
if [ -z "$FAIL_STAGE" ]; then
    MD5_SUM="$(md5sum "$APK" | cut -d' ' -f1)"
    GRADLE_MD5="$(grep -ao 'MD5=[0-9a-f]\{32\}' "$REL/pkg.log" | tail -1 | cut -d= -f2)"
    [ "$MD5_SUM" = "$GRADLE_MD5" ] || fail verify "md5-mismatch local=$MD5_SUM gradle=$GRADLE_MD5"
fi

BT="$(ls -d "$ANDROID_HOME"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
BADGING=""
if [ -z "$FAIL_STAGE" ]; then
    BADGING="$("$BT/aapt2" dump badging "$APK" 2>/dev/null | grep -a '^package:' | head -1)"
    echo "$BADGING" > "$REL/aapt2-badging.txt"
    echo "$BADGING" | grep -q "versionCode='$VERSION_CODE'" || fail verify "versionCode-mismatch want=$VERSION_CODE"
    echo "$BADGING" | grep -q "versionName='$VERSION'" || fail verify "versionName-mismatch want=$VERSION"
fi

CERT_SHA=""
if [ -z "$FAIL_STAGE" ]; then
    "$JAVA_HOME/bin/java" -jar "$BT/lib/apksigner.jar" verify --print-certs "$APK" > "$REL/cert.txt" 2>&1
    CERT_SHA="$(grep -ao 'SHA-256 digest: [0-9a-f:]*' "$REL/cert.txt" | head -1 | cut -d' ' -f3 | tr -d ':')"
    [ "$CERT_SHA" = "$EXPECTED_CERT" ] || fail verify "cert-mismatch got=$CERT_SHA"
fi

# ---- 归档（成功的段也要留证据；失败段留在 gate.log/pkg.log）----
if [ -f "$APK" ]; then
    cp -f "$APK" "$REL/carpet-sat-demo-$VERSION.apk"
fi
{
    echo "version=$VERSION code=$VERSION_CODE"
    echo "tests=$TOT fail=$FAILN err=$ERRN skip=$SKIPN"
    echo "tests_exec=$TEST_EXEC"
    echo "md5=$MD5_SUM"
    echo "cert_sha256=$CERT_SHA"
    echo "expected_cert=$EXPECTED_CERT"
    echo "git_head=$(cat "$REL/git-head.txt" 2>/dev/null)"
    echo "git_branch=$(cat "$REL/git-branch.txt" 2>/dev/null)"
    echo "finished=$(date '+%Y-%m-%d %H:%M:%S')"
} > "$REL/checksums.txt"

# ---- 失败通知（脱敏）----
if [ -n "$FAIL_STAGE" ]; then
    NOTIFY_FILE="$REL/notify-failure.txt"
    CASES="$(scan_failed_cases core/build/test-results apps/android/build/test-results/testDebugUnitTest)"
    compose_notify "$NOTIFY_FILE" "$VERSION" "$VERSION_CODE" "$FAIL_STAGE" "$FAIL_REASONS" "$CASES"
    {
        echo "gradle 任务行（末尾）："
        { grep -aE '^> Task .*(FAILED)?$|^FAILURE: Execution failed' "$REL/gate.log" 2>/dev/null
          grep -aE '^> Task .*(FAILED)?$|^FAILURE: Execution failed' "$REL/pkg.log" 2>/dev/null
        } | tail -6 | sed 's/^/  /'
    } >> "$NOTIFY_FILE"
    if [ "${RELEASE_NOTIFY:-1}" != "0" ]; then
        "$LARK_BIN" im +messages-send --chat-id "$CHAT_ID" --as bot --text @"$NOTIFY_FILE" \
            --idempotency-key "relfail-$VERSION-$(date +%Y%m%d%H%M%S)" > "$REL/notify-send.json" 2>&1
        echo "NOTIFY: sent (see $REL/notify-send.json)"
    else
        echo "NOTIFY: suppressed (RELEASE_NOTIFY=0), file kept at $NOTIFY_FILE"
    fi
    echo "RESULT: FAIL stage=$FAIL_STAGE"
    exit 1
fi

echo "RESULT: OK version=$VERSION tests=$TOT md5=$MD5_SUM cert=OK archive=$REL"
exit 0
