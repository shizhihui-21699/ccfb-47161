package com.mine.blast

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import scala.io.Source

/**
 * 命令行入口：
 *   blast verify <input.json> [output.json]   校核并输出报告（有 blocker 时退出码 1）
 *   blast serve [port]                        启动 HTTP 校核服务（默认 8080）
 *   blast selftest                            运行内置公式与分配自检
 *   blast help
 */
object Cli {

  def main(args: Array[String]): Unit = {
    args.toList match {
      case Nil =>
        Console.err.println(usage)
        sys.exit(1)
      case List("selftest") =>
        sys.exit(SelfTest.run())
      case List("verify", input) =>
        runVerify(input, None)
      case List("verify", input, output) =>
        runVerify(input, Some(output))
      case List("serve") =>
        Server.start(8080)
      case List("serve", portStr) =>
        Server.start(portStr.toIntOption.getOrElse {
          Console.err.println(s"非法端口: $portStr")
          sys.exit(2)
        })
      case List("help") | List("--help") | List("-h") =>
        println(usage)
      case other =>
        Console.err.println(s"未知命令: ${other.mkString(" ")}")
        Console.err.println(usage)
        sys.exit(2)
    }
  }

  private def runVerify(inputPath: String, outputPath: Option[String]): Unit = {
    val json =
      if (inputPath == "-") Source.stdin.mkString
      else Source.fromFile(inputPath, "UTF-8").mkString

    Service.verifyJson(json) match {
      case Left(err) =>
        Console.err.println(s"[ERROR] 请求解析/校验失败:\n$err")
        sys.exit(2)
      case Right(report) =>
        val out = Protocol.writeReportJson(report) + "\n"
        outputPath match {
          case Some(p) =>
            Files.writeString(Paths.get(p), out, StandardCharsets.UTF_8)
            println(s"报告已写入 $p  status=${report.status}  " +
              s"blockers=${report.summary.blockerCount} warnings=${report.summary.warningCount} infos=${report.summary.infoCount}")
          case None =>
            println(out)
        }
        if (report.status == "FAIL") sys.exit(1)
    }
  }

  val usage: String =
    """露天矿爆破装药与起爆网路校核服务 (blast-network-check)
      |
      |用法:
      |  sbt runMain com.mine.blast.Cli verify <input.json> [output.json]
      |  sbt runMain com.mine.blast.Server [port]   # HTTP 服务, 默认 8080
      |  sbt runMain com.mine.blast.Cli selftest    # 内置自检
      |
      |便捷脚本（自动探测 JDK；cli.sh 直连 java，stdout 只有报告 JSON，适合管道/jq）:
      |  ./scripts/cli.sh verify <input.json> [output.json]
      |  cat req.json | ./scripts/cli.sh verify -
      |  ./scripts/selftest.sh
      |  ./scripts/demo.sh
      |  ./scripts/serve.sh [port]
      |
      |命令:
      |  verify <input.json> [output.json]  装药/堵塞/振动/段别网路校核, 输出 JSON 报告
      |  serve [port]                       启动 HTTP 服务: POST /api/verify
      |  selftest                           公式与分配算法自检
      |  help                               显示本帮助
      |
      |输入示例见 examples/project.json；字段说明见 README.md。
      |退出码: 0=校核通过(PASS); 1=校核发现 blocker(FAIL); 2=输入/用法错误。
      """.stripMargin
}
