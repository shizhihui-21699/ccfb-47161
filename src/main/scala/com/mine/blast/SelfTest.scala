package com.mine.blast

import com.mine.blast.Domain._

/**
 * 零依赖自检：不引入测试框架，直接用断言验证关键公式与分配行为。
 * 运行：sbt runMain com.mine.blast.Cli selftest  （或 runMain com.mine.blast.SelfTest）
 * 全部通过返回 0，否则返回 1。
 */
object SelfTest {

  private var passed = 0
  private var failed = 0

  def run(): Int = {
    println("== 爆破校核引擎自检 ==")
    testSadovskyRoundTrip()
    testChargeAndStemming()
    testStemmingFailureDetected()
    testTimingWindowMerge()
    testAutoAssignmentSpreadsStages()
    testManualOverchargeDetected()
    testDeckDelayViolation()
    testJsonProtocol()
    println(s"\n自检结果: $passed 通过, $failed 失败")
    if (failed == 0) { println("SELFTEST OK"); 0 }
    else { println("SELFTEST FAILED"); 1 }
  }

  private def check(name: String, cond: Boolean, detail: String = ""): Unit =
    if (cond) { passed += 1; println(s"  [PASS] $name") }
    else { failed += 1; println(s"  [FAIL] $name  $detail") }

  private def approx(a: Double, b: Double, tol: Double = 1e-6): Boolean =
    math.abs(a - b) <= tol * math.max(1.0, math.abs(b))

  // 1. 反推药量代回正算必须恰好回到限值
  private def testSadovskyRoundTrip(): Unit = {
    val r = 120.0; val vLim = 2.0; val k = 180.0; val alpha = 1.65
    val qMax = Engine.maxChargeByVibration(r, vLim, k, alpha)
    val vBack = Engine.predictVelocity(qMax, r, k, alpha)
    check("萨道夫斯基反推-正算闭环", approx(vBack, vLim, 1e-9),
      s"qMax=$qMax vBack=$vBack vs limit=$vLim")
    // 距离越远允许药量越大；K 越大（岩性越软/衰减越强）允许药量越小
    check("Qmax 随 R 单调增", Engine.maxChargeByVibration(200, 2, 200, 1.7) > Engine.maxChargeByVibration(100, 2, 200, 1.7))
    check("Qmax 随 K 单调减", Engine.maxChargeByVibration(100, 2, 300, 1.8) < Engine.maxChargeByVibration(100, 2, 120, 1.55))
  }

  // 2. 标准孔装药与堵塞长度手算对照
  private def testChargeAndStemming(): Unit = {
    val req = BlastRequest(
      project = "t", holes = List(HoleInput("H1", depthM = 12.0, spacingM = 4.0, lithology = "granite")),
      receptors = Nil, lithologies = Map.empty,
      detonators = Defaults.standardDetonators, settings = Settings(), assignment = Nil
    )
    val hd = Engine.designHole(req.holes.head, req)
    val burden = 4.0 / 1.25 // 3.2
    val qExpected = 0.50 * 4.0 * burden * 12.0 // 76.8
    val kgPerM = 1150.0 * math.Pi * 0.07 * 0.07 // ~17.70
    val colExpected = qExpected / kgPerM
    check("装药量 Q=q·a·W·L", approx(hd.designChargeKg, qExpected, 1e-9), s"got ${hd.designChargeKg} expected $qExpected")
    check("装药柱长度", approx(hd.decks.head.chargeColumnM, colExpected, 1e-6),
      s"got ${hd.decks.head.chargeColumnM} expected $colExpected")
    check("顶部堵塞长度=孔深-装药柱", approx(hd.topStemmingM, 12.0 - colExpected, 1e-6),
      s"got ${hd.topStemmingM}")
    check("堵塞满足经验最小值", hd.stemmingOk && approx(hd.requiredStemmingM, 3.5, 1e-9),
      s"stem=${hd.topStemmingM} req=${hd.requiredStemmingM}")
  }

  // 3. 浅孔 + 大孔距应判堵塞不足
  private def testStemmingFailureDetected(): Unit = {
    val req = BlastRequest(
      project = "t",
      holes = List(HoleInput("SHALLOW", depthM = 4.5, spacingM = 5.0, lithology = "granite")),
      receptors = Nil, lithologies = Map.empty,
      detonators = Defaults.standardDetonators, settings = Settings(), assignment = Nil
    )
    val hd = Engine.designHole(req.holes.head, req)
    check("浅孔堵塞不足被识别", !hd.stemmingOk && hd.issues.exists(_.code == "STEMMING_INSUFFICIENT"),
      s"stem=${hd.topStemmingM} req=${hd.requiredStemmingM} issues=${hd.issues.map(_.code)}")
    check("给出满足堵塞的最大药量", hd.maxChargeForStemmingKg > 0 && hd.maxChargeForStemmingKg < hd.designChargeKg,
      s"maxQ=${hd.maxChargeForStemmingKg} design=${hd.designChargeKg}")
  }

  // 4. 大误差窗口的相邻段别必须合并为一个等效同段组
  private def testTimingWindowMerge(): Unit = {
    val dets = List(DetonatorStage(1, 0.0, 0.0), DetonatorStage(2, 25.0, 30.0))
    val req = BlastRequest(
      project = "t",
      holes = List(
        HoleInput("H1", 10, 4, "medium", x = 0, y = 0),
        HoleInput("H2", 10, 4, "medium", x = 4, y = 0)
      ),
      receptors = Nil, lithologies = Map.empty, detonators = dets, settings = Settings(),
      assignment = List(AssignmentItem("H1", None, 1), AssignmentItem("H2", None, 2))
    )
    val report = Service.verify(req)
    check("误差窗口叠合 -> 单组", report.groups.size == 1 && report.groups.head.merged &&
      report.groups.head.stages == List(1, 2), s"groups=${report.groups.map(g => (g.groupId, g.stages, g.merged))}")
    check("合并组药量为两孔之和", approx(report.groups.head.totalChargeKg,
      report.holes.map(_.designChargeKg).sum, 1e-6), s"q=${report.groups.head.totalChargeKg}")
  }

  // 5. 容量约束迫使自动分配使用多个段别且全部校核通过
  private def testAutoAssignmentSpreadsStages(): Unit = {
    val holes = (1 to 12).map(i => HoleInput(s"H$i", depthM = 10.0, spacingM = 4.0, lithology = "medium",
      x = (i - 1) * 4.0, y = 0.0)).toList
    val req = BlastRequest(
      project = "t", holes = holes,
      receptors = List(Receptor("R1", "测点", "village", allowableVCmS = 2.0, x = Some(120.0), y = Some(0.0))),
      lithologies = Map.empty, detonators = Defaults.standardDetonators, settings = Settings(), assignment = Nil
    )
    val report = Service.verify(req)
    check("自动分配后振动全部通过", report.vibrationChecks.forall(_.ok),
      s"checks=${report.vibrationChecks.map(c => (c.groupId, c.utilization, c.ok))}")
    check("容量约束导致使用至少 2 个段别", report.summary.usedStageCount >= 2,
      s"usedStages=${report.summary.usedStageCount}")
    check("报告状态 PASS", report.status == "PASS" && report.summary.blockerCount == 0,
      s"status=${report.status} issues=${report.issues.map(i => i.code)}")
    check("每个等效组利用率不超过 1", report.vibrationChecks.forall(_.utilization <= 1.001))
  }

  // 6. 人工把所有孔压到同一段 -> 必须报振动超限 FAIL
  private def testManualOverchargeDetected(): Unit = {
    val holes = (1 to 12).map(i => HoleInput(s"H$i", depthM = 10.0, spacingM = 4.0, lithology = "medium",
      x = (i - 1) * 4.0, y = 0.0)).toList
    val req = BlastRequest(
      project = "t", holes = holes,
      receptors = List(Receptor("R1", "测点", "village", allowableVCmS = 2.0, x = Some(120.0), y = Some(0.0))),
      lithologies = Map.empty, detonators = Defaults.standardDetonators, settings = Settings(),
      assignment = holes.map(h => AssignmentItem(h.id, None, 1))
    )
    val report = Service.verify(req)
    check("全同段方案被判 FAIL", report.status == "FAIL")
    check("存在 VIBRATION_LIMIT_EXCEEDED", report.issues.exists(_.code == "VIBRATION_LIMIT_EXCEEDED"),
      s"codes=${report.issues.map(_.code)}")
    val c = report.vibrationChecks.head
    check("超限组利用率 > 1", c.utilization > 1.0, s"util=${c.utilization}")
  }

  // 7. 同孔分层使用同段 -> 分层延时违规
  private def testDeckDelayViolation(): Unit = {
    val req = BlastRequest(
      project = "t",
      holes = List(HoleInput("HD", depthM = 14.0, spacingM = 4.0, lithology = "limestone",
        decks = List(DeckSpec(chargeFraction = 0.6, label = Some("下层")), DeckSpec(chargeFraction = 0.4, label = Some("上层"))))),
      receptors = Nil, lithologies = Map.empty, detonators = Defaults.standardDetonators, settings = Settings(),
      assignment = List(AssignmentItem("HD", Some("HD-D1"), 3), AssignmentItem("HD", Some("HD-D2"), 3))
    )
    val report = Service.verify(req)
    check("分层同段触发 DECK_DELAY_TOO_SHORT", report.issues.exists(_.code == "DECK_DELAY_TOO_SHORT"),
      s"issues=${report.issues.map(i => (i.code, i.message))}")
    check("报告 FAIL", report.status == "FAIL")
    // 改为满足时差的段别后应通过（无保护对象、无堵塞问题）
    val req2 = req.copy(assignment = List(AssignmentItem("HD", Some("HD-D1"), 3), AssignmentItem("HD", Some("HD-D2"), 5)))
    val report2 = Service.verify(req2)
    check("分层段别时差满足后通过", report2.status == "PASS" && report2.deckDelays.head.ok,
      s"status=${report2.status} deck=${report2.deckDelays} issues=${report2.issues.map(_.code)}")
  }

  // 8. JSON 协议：最小请求可解码且缺省参数补齐
  private def testJsonProtocol(): Unit = {
    val json =
      """{"project":"自检","holes":[{"id":"H1","depthM":12,"spacingM":4,"lithology":"granite"}],"receptors":[]}"""
    Protocol.readRequest(json) match {
      case Left(e) => check("最小 JSON 请求解码", cond = false, e)
      case Right(req) =>
        check("最小 JSON 请求解码", req.holes.size == 1 && req.detonators.size == 20 &&
          req.settings.holeDiameterMm == 140.0 && req.receptors.isEmpty)
        val report = Service.verify(req)
        val encoded = Protocol.writeReportJson(report)
        com.mine.blast.json.JsParser.parse(encoded) match {
          case Left(e) => check("报告 JSON 可回解析", cond = false, e)
          case Right(v) =>
            val status = com.mine.blast.json.Js.str(v, "status")
            check("报告 JSON 可回解析且状态 PASS", status.contains("PASS"), s"status=$status")
        }
    }
    // 非法 JSON 返回 Left
    check("非法 JSON 返回错误", Protocol.readRequest("{not json").isLeft)
  }
}
