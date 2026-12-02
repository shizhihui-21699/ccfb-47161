#!/usr/bin/env bash
# 启动 HTTP 校核服务：./scripts/serve.sh [port]，默认 8080。
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
PORT="${1:-8080}"

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
  for p in \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home; do
    if [ -x "$p/bin/java" ]; then export JAVA_HOME="$p"; break; fi
  done
fi
export PATH="/opt/homebrew/bin:${JAVA_HOME:-}/bin:$PATH"

echo "启动爆破校核 HTTP 服务，端口 ${PORT} ..."
exec sbt -batch "runMain com.mine.blast.Server ${PORT}"
