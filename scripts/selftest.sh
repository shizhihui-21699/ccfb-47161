#!/usr/bin/env bash
# 运行内置自检（24 项公式/分配断言）。
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

# 选择一个可用的 JDK 17/21（本机 /usr/bin/java 可能是 macOS 占位程序）
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
  for p in \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home; do
    if [ -x "$p/bin/java" ]; then export JAVA_HOME="$p"; break; fi
  done
fi
export PATH="/opt/homebrew/bin:${JAVA_HOME:-}/bin:$PATH"

exec sbt -batch "runMain com.mine.blast.Cli selftest"
