package com.mine.blast

import com.mine.blast.Domain._
import com.mine.blast.json.Js

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import scala.collection.mutable.ListBuffer

/**
 * 服务门面：JSON 入参 -> 语义校验 -> 引擎计算 -> 报告。
 * CLI 与 HTTP Server 都只依赖这一个入口。
 */
object Service {

  private val TimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
  private val SeverityOrder = Map("blocker" -> 0, "warning" -> 1, "info" -> 2)

  def verifyJson(input: String): Either[String, Report] =
    Protocol.readRequest(input).flatMap { req =>
      validate(req) match {
        case Nil => Right(verify(req))
        case errs => Left(errs.mkString("\n"))
      }
    }

  /** 请求级语义校验（语法层错误已在 Protocol 解码时抛出）。 */
  def validate(req: BlastRequest): List[String] = {
    val errs = ListBuffer[String]()
    if (req.holes.isEmpty) errs += "holes 不能为空"
    val holeIds = req.holes.map(_.id)
    holeIds.groupBy(identity).collect { case (id, xs) if xs.size > 1 => errs += s"炮孔 id 重复: $id" }
    req.holes.foreach { h =>
      if (h.depthM <= 0) errs += s"炮孔 ${h.id} 的 depthM 必须为正数"
      if (h.spacingM <= 0) errs += s"炮孔 ${h.id} 的 spacingM 必须为正数"
      if (h.lithology.isBlank) errs += s"炮孔 ${h.id} 的 lithology 不能为空"
      h.decks.foreach { d =>
        if (d.chargeFraction <= 0) errs += s"炮孔 ${h.id} 存在非正的分层 chargeFraction"
      }
    }
    val recIds = req.receptors.map(_.id)
    recIds.groupBy(identity).collect { case (id, xs) if xs.size > 1 => errs += s"保护对象 id 重复: $id" }
    req.receptors.foreach { r =>
      if (r.allowableVCmS <= 0) errs += s"保护对象 ${r.id} 的 allowableVCmS 必须为正数"
      if (r.distanceM.isEmpty && (r.x.isEmpty || r.y.isEmpty))
        errs += s"保护对象 ${r.id}(${r.name}) 必须提供 distanceM，或同时提供 x/y 坐标"
    }
    req.settings.distanceMode match {
      case "horizontal" | "3d" =>
      case other => errs += s"settings.distanceMode 只支持 horizontal 或 3d，实际为 '$other'"
    }
    if (req.settings.holeDiameterMm <= 0) errs += "settings.holeDiameterMm 必须为正数"
    if (req.settings.explosiveDensityKgM3 <= 0) errs += "settings.explosiveDensityKgM3 必须为正数"
    if (req.settings.patternDensityCoeff <= 0) errs += "settings.patternDensityCoeff 必须为正数"
    if (req.settings.chargeSafetyFactor <= 0) errs += "settings.chargeSafetyFactor 必须为正数"
    if (req.settings.minDeckDelayMs < 0) errs += "settings.minDeckDelayMs 不能为负"
    val stageNums = req.detonators.map(_.stage)
    stageNums.groupBy(identity).collect { case (st, xs) if xs.size > 1 => errs += s"雷管段别重复: $st" }
    req.assignment.foreach { a =>
      if (a.stage <= 0) errs += s"assignment 中 ${a.holeId} 的 stage 必须为正整数"
    }
    errs.toList
  }

  def verify(req: BlastRequest): Report = {
    val now = LocalDateTime.now().format(TimeFmt)
    val designs = Engine.designHoles(req)
    val events = Engine.toEvents(designs)
    val table = Engine.stageTableOf(req)
    val eventKeys = events.map(_.key).toSet

    // ---- 人工段别解析 ----
    val assignmentIssues = ListBuffer[Issue]()
    val manual = scala.collection.mutable.Map[String, Int]()
    val seenItems = scala.collection.mutable.Set[String]()
    req.assignment.foreach { item =>
      val itemKey = s"${item.holeId}/${item.deckId.getOrElse("*")}#${item.stage}"
      val designOpt = designs.find(_.hole.id == item.holeId)
      val resolved: Option[String] = designOpt match {
        case None =>
          assignmentIssues += Issue("ASSIGNMENT_TARGET_INVALID", "blocker", item.holeId,
            s"段别分配引用了不存在的炮孔 '${item.holeId}'（段别 ${item.stage}）")
          None
        case Some(hd) =>
          item.deckId match {
            case Some(did) =>
              if (hd.decks.exists(_.deckId == did)) Some(s"${item.holeId}#$did")
              else {
                assignmentIssues += Issue("ASSIGNMENT_TARGET_INVALID", "blocker", item.holeId,
                  s"炮孔 ${item.holeId} 不存在分层 '$did'，可选层: ${hd.decks.map(_.deckId).mkString(", ")}")
                None
              }
            case None =>
              hd.decks match {
                case d :: Nil => Some(s"${item.holeId}#${d.deckId}")
                case _ =>
                  assignmentIssues += Issue("ASSIGNMENT_DECK_REQUIRED", "blocker", item.holeId,
                    s"炮孔 ${item.holeId} 为分层装药（${hd.decks.size} 层），assignment 必须用 deckId 指定具体分层")
                  None
              }
          }
      }
      resolved.foreach { key =>
        if (!eventKeys.contains(key)) {
          assignmentIssues += Issue("ASSIGNMENT_TARGET_INVALID", "blocker", item.holeId, s"分配键 $key 不在发火事件列表中")
        }
        if (seenItems.contains(key)) {
          assignmentIssues += Issue("ASSIGNMENT_DUPLICATE", "blocker", key, s"分层 $key 在 assignment 中被重复指定段别")
        }
        seenItems += key
        if (!table.contains(item.stage)) {
          assignmentIssues += Issue("UNKNOWN_DETONATOR_STAGE", "blocker", key,
            s"指定的雷管段别 ${item.stage} 不在 detonators 表中（可用段别: ${table.keys.toList.sorted.mkString(",")}）；时序将按名义 ${item.stage * 25} ms 估算")
        }
        manual(key) = item.stage
      }
    }

    val fullManual = req.assignment.nonEmpty && manual.keySet == eventKeys &&
      assignmentIssues.count(_.severity == "blocker") == 0
    val (assignment, allocIssues, autoFilled) =
      if (fullManual) (manual.toMap, List.empty[Issue], 0)
      else {
        val (a, iss) = Engine.assignEvents(events, req, manual.toMap)
        val filled = events.count(e => !manual.contains(e.key))
        if (req.assignment.nonEmpty && filled > 0)
          assignmentIssues += Issue("ASSIGNMENT_PARTIAL_AUTO", "info", "network",
            s"人工 assignment 覆盖 ${manual.size}/${events.size} 个发火单元，其余 $filled 个由算法按振动容量自动补配")
        (a, iss, filled)
      }
    assignmentIssues ++= allocIssues

    // ---- 时序分组与振动校核 ----
    val groups = Engine.buildGroups(events, assignment, table)
    val eventById = events.map(e => e.key -> e).toMap
    val checks = groups.flatMap(g => Engine.checkGroup(g, eventById, req))
    val limits = Engine.receptorLimitRows(req, designs)
    val deckDelays = Engine.deckDelayRows(designs, assignment, table, req.settings.minDeckDelayMs)
    val stageRows = Engine.stageRows(events, assignment, table)

    // ---- 汇总问题 ----
    val issues = ListBuffer[Issue]()
    designs.foreach(hd => issues ++= hd.issues)
    issues ++= assignmentIssues

    checks.filter(!_.ok).foreach { c =>
      issues += Issue(
        code = "VIBRATION_LIMIT_EXCEEDED",
        severity = "blocker",
        target = c.groupId,
        message = s"${c.groupId}（段别 ${c.stages.mkString("/")}）在保护对象 ${c.receptorName}(${c.receptorId}) 处振动超限：" +
          s"距离 ${c.distanceM} m，按 K=${c.k}、α=${c.alpha} 预测 v=${c.predictedVCmS} cm/s，" +
          s"限值 [v]=${c.limitVCmS} cm/s；该等效同段总药量 ${Js.round(c.totalChargeKg, 1)} kg，对应反推上限 ${c.allowableChargeKg} kg，" +
          s"利用率 ${c.utilization * 100}%",
        details = Map(
          "predictedVCmS" -> c.predictedVCmS, "limitVCmS" -> c.limitVCmS,
          "totalChargeKg" -> c.totalChargeKg,
          "allowableChargeKg" -> c.allowableChargeKg, "utilization" -> c.utilization,
          "distanceM" -> c.distanceM
        )
      )
    }

    deckDelays.filter(!_.ok).foreach { d =>
      issues += Issue("DECK_DELAY_TOO_SHORT", "blocker", d.holeId,
        s"孔 ${d.holeId} 分层装药上下层段别 ${d.stages.mkString("/")} 的名义延时差 ${d.nominalGapsMs.mkString("/")} ms " +
          s"小于要求的 ${d.requiredGapMs} ms，孔内分层可能同时起爆")
    }
    deckDelays.filter(d => d.ok && d.windowsOverlap).foreach { d =>
      issues += Issue("DECK_TIMING_OVERLAP", "warning", d.holeId,
        s"孔 ${d.holeId} 分层段别 ${d.stages.mkString("/")} 的雷管误差窗口相互重叠，实际可能叠合；已按合并药量进入振动分组校核")
    }

    groups.filter(_.merged).foreach { g =>
      issues += Issue("DELAY_WINDOW_MERGED", "info", g.groupId,
        s"${g.groupId} 由段别 ${g.stageRefs.mkString("/")} 因延期误差窗口叠合而成（名义 ${Js.round(g.nominalDelayMs, 0)} ms，" +
          s"发火窗口 ${Js.round(g.windowLowMs, 0)}~${Js.round(g.windowHighMs, 0)} ms），已按合并总药量 ${Js.round(g.totalChargeKg, 1)} kg 校核")
    }

    req.settings.maxStageChargeKg.foreach { cap =>
      stageRows.filter(s => s.used && s.stageChargeKg > cap + 1e-6).foreach { s =>
        issues += Issue("STAGE_CHARGE_LIMIT", "blocker", s"stage-${s.stage}",
          s"第 ${s.stage} 段合计药量 ${s.stageChargeKg} kg 超过全局单段上限 ${cap} kg")
      }
    }

    val sortedIssues = issues.toList.sortBy(i => (SeverityOrder.getOrElse(i.severity, 9), i.code, i.target))
    val blockers = sortedIssues.count(_.severity == "blocker")
    val warnings = sortedIssues.count(_.severity == "warning")
    val infos = sortedIssues.count(_.severity == "info")

    // ---- 建议 ----
    val recommendations = buildRecommendations(req, designs, groups, checks, sortedIssues, assignmentGenerated = !fullManual)

    val holeReports = designs.map { hd =>
      HoleReport(
        holeId = hd.hole.id,
        lithology = hd.lithology.key,
        lithologyDisplayName = hd.lithology.displayName,
        diameterMm = hd.diameterM * 1000,
        spacingM = hd.hole.spacingM,
        burdenM = hd.burdenM,
        depthM = hd.hole.depthM,
        x = hd.hole.x,
        y = hd.hole.y,
        rockVolumeM3 = hd.rockVolumeM3,
        powderFactorKgPerM3 = hd.lithology.powderFactorKgPerM3,
        designChargeKg = hd.designChargeKg,
        totalChargeColumnM = hd.totalChargeColumnM,
        topStemmingM = hd.topStemmingM,
        requiredStemmingM = hd.requiredStemmingM,
        stemmingMarginM = hd.stemmingMarginM,
        stemmingOk = hd.stemmingOk,
        maxChargeForStemmingKg = hd.maxChargeForStemmingKg,
        decks = hd.decks.map(d => DeckReport(d.deckId, d.label, d.fraction, d.chargeKg, d.chargeColumnM, d.depthMidM, d.intervalStemmingM)),
        issues = hd.issues
      )
    }

    val totalCharge = events.map(_.chargeKg).sum
    val maxStageQ = stageRows.filter(_.used).map(_.stageChargeKg).maxOption.getOrElse(0.0)
    val summary = ReportSummary(
      holeCount = req.holes.size,
      deckEventCount = events.size,
      receptorCount = req.receptors.size,
      usedStageCount = stageRows.count(_.used),
      groupCount = groups.size,
      mergedGroupCount = groups.count(_.merged),
      totalChargeKg = totalCharge,
      maxStageChargeKg = maxStageQ,
      blockerCount = blockers,
      warningCount = warnings,
      infoCount = infos
    )

    Report(
      project = req.project,
      generatedAt = now,
      status = if (blockers > 0) "FAIL" else "PASS",
      assignmentGenerated = !fullManual,
      summary = summary,
      vibrationLimits = limits,
      holes = holeReports,
      stages = stageRows,
      groups = groups.map(g => GroupReport(g.groupId, g.stageRefs, g.merged, g.nominalDelayMs, g.windowLowMs, g.windowHighMs, g.totalChargeKg, g.eventKeys)),
      vibrationChecks = checks,
      deckDelays = deckDelays,
      issues = sortedIssues,
      recommendations = recommendations
    )
  }

  private def buildRecommendations(
      req: BlastRequest,
      designs: List[HoleDesign],
      groups: List[TimingGroup],
      checks: List[VibrationCheckRow],
      issues: List[Issue],
      assignmentGenerated: Boolean
  ): List[String] = {
    val recs = ListBuffer[String]()
    val failedChecks = checks.filter(!_.ok)
    if (failedChecks.nonEmpty) {
      failedChecks.take(6).foreach { c =>
        val excess = c.totalChargeKg - c.allowableChargeKg
        recs += s"振动整改：${c.groupId}（段别 ${c.stages.mkString("/")}）对 ${c.receptorName} 超限（预测 ${c.predictedVCmS} vs 限值 ${c.limitVCmS} cm/s），" +
          s"该等效同段药量需从 ${Js.round(c.totalChargeKg, 1)} kg 降至约 ${Js.round(c.allowableChargeKg, 1)} kg 以下（削减约 ${Js.round(excess, 1)} kg）；" +
          s"可把组内部分炮孔改派到相邻后续段别（注意段别误差窗口可能叠合），或降低该组单孔药量/调整孔网。"
      }
      if (failedChecks.size > 6) recs += s"另有 ${failedChecks.size - 6} 条振动超限校核见 vibrationChecks / issues。"
    }
    issues.filter(_.code == "STEMMING_INSUFFICIENT").foreach { i =>
      designs.find(_.hole.id == i.target).foreach { hd =>
        recs += s"堵塞整改：孔 ${hd.hole.id} 顶部堵塞不足（实际 ${Js.round(hd.topStemmingM, 2)} m / 要求 ${Js.round(hd.requiredStemmingM, 2)} m）；" +
          s"按最小堵塞反算单孔装药量不宜超过 ${Js.round(hd.maxChargeForStemmingKg, 1)} kg，或增加堵塞长度、减小孔距/单耗、适当加深孔。"
      }
    }
    issues.filter(_.code == "HOLE_LENGTH_EXCEEDED").foreach { i =>
      recs += s"孔 ${i.target} 孔深容纳不下装药与间隔堵塞，应加深钻孔或改用小直径/高密度装药。"
    }
    issues.filter(_.code == "DECK_DELAY_TOO_SHORT").foreach { i =>
      recs += s"网路整改：${i.message}；请为同孔分层选用名义时差不小于 ${req.settings.minDeckDelayMs} ms 的不同段别。"
    }
    issues.filter(_.code == "NO_FEASIBLE_STAGE").foreach { i =>
      recs += s"段别分配无解：${i.message}；可考虑增加雷管段别数量、放宽（经评估的）振动限值、在保护对象一侧减小孔网参数或采用更精细的逐孔微差。"
    }
    groups.filter(_.merged).foreach { g =>
      recs += s"时序提示：${g.groupId} 内段别 ${g.stageRefs.mkString("、")} 的延期误差窗口叠合，建议加大相邻段名义时差或选用误差更窄的雷管，使实际发火不叠段。"
    }
    if (recs.isEmpty) {
      val maxUtil = checks.map(_.utilization).maxOption.getOrElse(0.0)
      recs += s"校核通过：${req.holes.size} 个炮孔、${groups.size} 个等效同段组对 ${req.receptors.size} 个保护对象的振动校核均满足限值" +
        s"（最大利用率 ${Js.round(maxUtil * 100, 1)}%），堵塞长度与分层延时均满足经验要求。" +
        (if (assignmentGenerated) "段别分配由算法按振动容量自动生成，施工前请由爆破工程师结合现场雷管实测延期复核。"
         else "当前为人工指定网路的校核结果，施工前请由爆破工程师结合现场雷管实测延期复核。")
      recs += "提示：K、α 为岩性经验值，正式设计应依据现场爆破振动监测回归结果更新 lithologies 参数。"
    }
    recs.toList
  }
}
