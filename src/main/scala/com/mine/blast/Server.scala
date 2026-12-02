package com.mine.blast

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.{CountDownLatch, Executors}

/**
 * 基于 JDK 内置 com.sun.net.httpserver 的轻量 HTTP 服务，无第三方依赖。
 *
 *   GET  /health        健康检查
 *   GET  /              服务说明页（中文）
 *   POST /api/verify    请求体为校核输入 JSON，返回校核报告 JSON
 */
object Server {

  /** 直接入口：runMain com.mine.blast.Server [port]，默认 8080。 */
  def main(args: Array[String]): Unit = {
    val port = args.headOption.flatMap(_.toIntOption).getOrElse(8080)
    start(port)
  }

  def start(port: Int): Unit = {
    val server = HttpServer.create(new InetSocketAddress(port), 0)

    server.createContext("/health", (ex: HttpExchange) =>
      respond(ex, 200, """{"status":"ok","service":"blast-network-check"}""", "application/json; charset=utf-8"))

    server.createContext("/api/verify", (ex: HttpExchange) => {
      if (ex.getRequestMethod != "POST") {
        respond(ex, 405, Protocol.errorJson("仅支持 POST /api/verify"), "application/json; charset=utf-8")
      } else {
        val body = new String(ex.getRequestBody.readAllBytes(), StandardCharsets.UTF_8)
        Service.verifyJson(body) match {
          case Left(err) =>
            respond(ex, 400, Protocol.errorJson(err), "application/json; charset=utf-8")
          case Right(report) =>
            respond(ex, 200, Protocol.writeReportJson(report), "application/json; charset=utf-8")
        }
      }
    })

    server.createContext("/", (ex: HttpExchange) => {
      val path = ex.getRequestURI.getPath
      if (path == "/" || path == "/index.html")
        respond(ex, 200, indexHtml, "text/html; charset=utf-8")
      else
        respond(ex, 404, Protocol.errorJson(s"路径不存在: $path"), "application/json; charset=utf-8")
    })

    server.setExecutor(Executors.newFixedThreadPool(8))
    server.start()
    // scalastyle:off println
    println(s"[blast] 露天矿爆破装药与起爆网路校核服务已启动: http://127.0.0.1:$port")
    println(s"[blast] 校核接口: POST http://127.0.0.1:$port/api/verify")
    println(s"[blast] 按 Ctrl+C 停止")
    // scalastyle:on println

    val shutdown = new CountDownLatch(1)
    Runtime.getRuntime.addShutdownHook(new Thread(() => {
      server.stop(0)
      shutdown.countDown()
    }))
    shutdown.await()
  }

  private def respond(ex: HttpExchange, code: Int, body: String, contentType: String): Unit = {
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    ex.getResponseHeaders.set("Content-Type", contentType)
    ex.getResponseHeaders.set("Access-Control-Allow-Origin", "*")
    ex.sendResponseHeaders(code, bytes.length)
    val os = ex.getResponseBody
    try os.write(bytes) finally os.close()
  }

  private val indexHtml: String =
    """<!doctype html>
      |<html lang="zh-CN"><head><meta charset="utf-8">
      |<meta name="viewport" content="width=device-width, initial-scale=1">
      |<title>爆破装药与起爆网路校核服务</title>
      |<style>
      |body{font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;max-width:860px;margin:0 auto;padding:32px 20px;color:#1f2933;line-height:1.7}
      |h1{font-size:24px;margin-bottom:4px} .sub{color:#66788a;margin-top:0}
      |code,pre{background:#f4f6f8;border-radius:6px} code{padding:2px 6px;font-size:13px}
      |pre{padding:14px 16px;overflow-x:auto;font-size:13px}
      |.card{border:1px solid #e1e7ef;border-radius:10px;padding:16px 20px;margin:18px 0;box-shadow:0 1px 2px rgba(16,42,67,.04)}
      |table{border-collapse:collapse;width:100%;font-size:14px} td,th{border:1px solid #e1e7ef;padding:6px 10px;text-align:left}
      |th{background:#f4f6f8} .ok{color:#1a7f37;font-weight:600}.bad{color:#c0392b;font-weight:600}
      |</style></head><body>
      |<h1>露天矿爆破装药与起爆网路校核服务</h1>
      |<p class="sub">Scala 3 · 零第三方依赖 · 装药/堵塞计算 · 萨道夫斯基振动反算 · 雷管段别分配与延时叠合校核</p>
      |<div class="card">
      |<h3>接口</h3>
      |<table>
      |<tr><th>方法</th><th>路径</th><th>说明</th></tr>
      |<tr><td>GET</td><td><code>/health</code></td><td>健康检查</td></tr>
      |<tr><td>POST</td><td><code>/api/verify</code></td><td>请求体为设计输入 JSON，返回校核报告 JSON（status: PASS/FAIL）</td></tr>
      |</table>
      |</div>
      |<div class="card">
      |<h3>调用示例</h3>
      |<pre>curl -s -X POST http://127.0.0.1:8080/api/verify \
  |  -H 'Content-Type: application/json; charset=utf-8' \
  |  --data-binary @examples/project.json | jq .status</pre>
      |</div>
      |<div class="card">
      |<h3>核心模型</h3>
      |<p>装药量 <code>Q = q·a·W·L</code>（q 按岩性经验取）；装药柱长 <code>lc = Q/(ρ·πd²/4)</code>；
      |顶部堵塞 <code>lt = L − Σlc − 层间堵塞</code>，要求 <code>lr = max(kc·W, kd·d)</code>。</p>
      |<p>振动（GB 6722 萨道夫斯基）：<code>v = K·(Q^(1/3)/R)^α</code>，
      |按保护对象限值反推单段最大药量 <code>Qmax = R³·(v[ ]/K)^(3/α)</code>；
      |同一延时窗口叠合的段别药量合并校核；同孔分层延时差不得小于配置值。</p>
      |</div>
      |<p style="color:#8a97a8;font-size:12px">K、α、q 为经验默认值，正式设计应以现场振动监测回归与雷管实测延期为准。</p>
      |</body></html>""".stripMargin
}
