#!/usr/bin/env bash
# 用主示例 examples/project.json 跑一次完整校核，刷新 examples/project.report.json。
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
  for p in \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home; do
    if [ -x "$p/bin/java" ]; then export JAVA_HOME="$p"; break; fi
  done
fi
export PATH="/opt/homebrew/bin:${JAVA_HOME:-}/bin:$PATH"

# PASS 时退出码 0；若示例被改成 FAIL，set -e 会让脚本非零退出
sbt -batch "runMain com.mine.blast.Cli verify examples/project.json examples/project.report.json"
echo "报告: examples/project.report.json"
