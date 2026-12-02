// 露天矿爆破装药与起爆网路校核服务
// 纯 Scala 标准库实现，不依赖任何第三方库，便于离线/受限环境构建。
ThisBuild / organization := "com.mine"
ThisBuild / organizationName := "mine-blast"
ThisBuild / version := "0.1.0"
ThisBuild / scalaVersion := "3.3.4"

lazy val root = (project in file("."))
  .settings(
    name := "blast-network-check",
    // 默认主类为命令行入口；HTTP 服务用 runMain com.mine.blast.Server 启动
    Compile / mainClass := Some("com.mine.blast.Cli"),
    run / fork := true,
    javaOptions += "-Dfile.encoding=UTF-8",
    // 代码中全部使用显式类型与纯函数，关闭增量之外的冗余告警噪音
    scalacOptions ++= Seq("-deprecation", "-feature")
  )
