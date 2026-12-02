#!/usr/bin/env bash
# 直接用 java 运行校核 CLI：stdout 只有程序自身输出（报告 JSON），方便接 jq/管道。
# 用法与 Cli 一致：
#   scripts/cli.sh verify <input.json> [output.json]
#   cat request.json | scripts/cli.sh verify -
#   scripts/cli.sh selftest
#   scripts/cli.sh help
#
# 说明：规范的构建/运行方式是 `sbt runMain ...`；本脚本仅为获得干净 stdout 的
# 便捷包装，它复用 sbt 编译产物与本机 Coursier/Ivy 缓存中的 Scala 运行时 jar。
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# 选择可用 JDK（/usr/bin/java 在部分 macOS 上是未装 JRE 的占位程序）
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
  for p in \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home; do
    if [ -x "$p/bin/java" ]; then export JAVA_HOME="$p"; break; fi
  done
fi
export PATH="/opt/homebrew/bin:${JAVA_HOME:-}/bin:$PATH"
JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/java}"
[ -x "${JAVA_BIN:-}" ] || JAVA_BIN="$(command -v java)"

# 确保代码已编译；sbt 日志走 stderr、stdin 接 /dev/null，
# 既不污染报告 stdout，也不会吃掉透传给最终 java 进程的请求 JSON。
sbt -batch compile </dev/null 1>&2

# 项目 classes：兼容 sbt 1（target/scala-*/classes）与 sbt 2（target/out/jvm/.../classes）
CLASSES="$(find target -type d -path '*blast-network-check/classes' 2>/dev/null | head -n1 || true)"
if [ -z "$CLASSES" ]; then
  CLASSES="$(find target -type d -name classes -path '*scala-3*' 2>/dev/null | head -n1 || true)"
fi
[ -n "$CLASSES" ] || { echo "未找到编译产物，请先运行 sbt compile" >&2; exit 2; }

# 缓存根目录（只保留存在的，避免 find 对缺失路径返回非零）
CACHE_ROOTS=()
for r in "$HOME/Library/Caches/Coursier" "$HOME/.ivy2/cache" "$HOME/.cache/coursier"; do
  [ -d "$r" ] && CACHE_ROOTS+=("$r")
done

# 从 build.sbt 读取项目 Scala 版本，优先选同版本 runtime
SCALA_VER="$(grep -E '^[[:space:]]*ThisBuild[[:space:]]*/[[:space:]]*scalaVersion|scalaVersion' build.sbt \
  | head -n1 | sed -E 's/.*"([0-9]+\.[0-9]+\.[0-9]+)".*/\1/')"

pick_jar() {
  local glob="$1" prefer_version="${2:-}"
  [ ${#CACHE_ROOTS[@]} -eq 0 ] && return 0
  local all exact
  all="$(find "${CACHE_ROOTS[@]}" -name "$glob" -type f 2>/dev/null \
    | grep -v -E 'sources|javadoc' || true)"
  if [ -n "$prefer_version" ]; then
    exact="$(printf '%s\n' "$all" | grep -F "/$prefer_version/" | head -n1 || true)"
    if [ -n "$exact" ]; then printf '%s\n' "$exact"; return 0; fi
  fi
  printf '%s\n' "$all" | sort -V | tail -n1
}

SCALA3_JAR="$(pick_jar 'scala3-library_3-*.jar' "$SCALA_VER")"
SCALA_LIB_JAR="$(pick_jar 'scala-library-2.13.*.jar' '')"

CP="$CLASSES"
[ -n "$SCALA3_JAR" ] && CP="$CP:$SCALA3_JAR"
[ -n "$SCALA_LIB_JAR" ] && CP="$CP:$SCALA_LIB_JAR"

exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -cp "$CP" com.mine.blast.Cli "$@"
