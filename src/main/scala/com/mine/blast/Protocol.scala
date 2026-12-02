package com.mine.blast

import com.mine.blast.Domain._
import com.mine.blast.json._

/**
 * JSON 协议层：把外部 JSON 解码为 [[BlastRequest]]，把 [[Report]] 编码为 JSON。
 * 结构字段名与 README 中的接口约定一致；缺省字段全部可省略。
 */
object Protocol {

  final class ProtocolException(message: String) extends RuntimeException(message)

  def readRequest(json: String): Either[String, BlastRequest] =
    JsParser.parse(json).flatMap { v =>
      try Right(decodeRequest(v))
      catch { case e: ProtocolException => Left(e.getMessage) }
    }

  def writeReport(report: Report): JsValue = {
    val sm = report.summary
    jo(
      "project" -> JsStr(report.project),
      "generatedAt" -> JsStr(report.generatedAt),
      "status" -> JsStr(report.status),
      "assignmentGenerated" -> JsBool(report.assignmentGenerated),
      "summary" -> jo(
        "holeCount" -> JsNum(sm.holeCount),
        "deckEventCount" -> JsNum(sm.deckEventCount),
        "receptorCount" -> JsNum(sm.receptorCount),
        "usedStageCount" -> JsNum(sm.usedStageCount),
        "groupCount" -> JsNum(sm.groupCount),
        "mergedGroupCount" -> JsNum(sm.mergedGroupCount),
        "totalChargeKg" -> JsNum(Js.round(sm.totalChargeKg, 1)),
        "maxStageChargeKg" -> JsNum(Js.round(sm.maxStageChargeKg, 1)),
        "blockerCount" -> JsNum(sm.blockerCount),
        "warningCount" -> JsNum(sm.warningCount),
        "infoCount" -> JsNum(sm.infoCount)
      ),
      "vibrationLimits" -> JsArr(report.vibrationLimits.map(encodeReceptorLimit)),
      "holes" -> JsArr(report.holes.map(encodeHole)),
      "network" -> jo(
        "stages" -> JsArr(report.stages.map(encodeStage)),
        "groups" -> JsArr(report.groups.map(encodeGroup)),
        "deckDelays" -> JsArr(report.deckDelays.map(encodeDeckDelay))
      ),
      "vibrationChecks" -> JsArr(report.vibrationChecks.map(encodeCheck)),
      "issues" -> JsArr(report.issues.map(encodeIssue)),
      "recommendations" -> JsArr(report.recommendations.map(JsStr.apply))
    )
  }

  def writeReportJson(report: Report): String = writeReport(report).pretty

  def errorJson(message: String): String =
    jo("ok" -> JsBool(false), "error" -> JsStr(message)).pretty

  // ---------------- 编码 ----------------

  private def encodeIssue(i: Issue): JsValue = jo(
    "code" -> JsStr(i.code),
    "severity" -> JsStr(i.severity),
    "target" -> JsStr(i.target),
    "message" -> JsStr(i.message),
    "details" -> JsObj(i.details.toList.map { case (k, v) => k -> JsNum(Js.round(v, 3)) })
  )

  private def encodeDeck(d: DeckReport): JsValue = jo(
    "deckId" -> JsStr(d.deckId),
    "label" -> JsStr(d.label),
    "fraction" -> JsNum(Js.round(d.fraction, 4)),
    "chargeKg" -> JsNum(Js.round(d.chargeKg, 2)),
    "chargeColumnM" -> JsNum(Js.round(d.chargeColumnM, 3)),
    "depthMidM" -> JsNum(Js.round(d.depthMidM, 2)),
    "intervalStemmingM" -> JsNum(Js.round(d.intervalStemmingM, 2))
  )

  private def encodeHole(h: HoleReport): JsValue = jo(
    "holeId" -> JsStr(h.holeId),
    "lithology" -> JsStr(h.lithology),
    "lithologyDisplayName" -> JsStr(h.lithologyDisplayName),
    "diameterMm" -> JsNum(Js.round(h.diameterMm, 1)),
    "spacingM" -> JsNum(Js.round(h.spacingM, 3)),
    "burdenM" -> JsNum(Js.round(h.burdenM, 3)),
    "depthM" -> JsNum(Js.round(h.depthM, 3)),
    "x" -> JsNum(Js.round(h.x, 2)),
    "y" -> JsNum(Js.round(h.y, 2)),
    "rockVolumeM3" -> JsNum(Js.round(h.rockVolumeM3, 2)),
    "powderFactorKgPerM3" -> JsNum(Js.round(h.powderFactorKgPerM3, 3)),
    "designChargeKg" -> JsNum(Js.round(h.designChargeKg, 2)),
    "totalChargeColumnM" -> JsNum(Js.round(h.totalChargeColumnM, 3)),
    "topStemmingM" -> JsNum(Js.round(h.topStemmingM, 2)),
    "requiredStemmingM" -> JsNum(Js.round(h.requiredStemmingM, 2)),
    "stemmingMarginM" -> JsNum(Js.round(h.stemmingMarginM, 2)),
    "stemmingOk" -> JsBool(h.stemmingOk),
    "maxChargeForStemmingKg" -> JsNum(Js.round(h.maxChargeForStemmingKg, 1)),
    "decks" -> JsArr(h.decks.map(encodeDeck)),
    "issues" -> JsArr(h.issues.map(encodeIssue))
  )

  private def encodeEvent(e: EventRow): JsValue = jo(
    "holeId" -> JsStr(e.holeId),
    "deckId" -> JsStr(e.deckId),
    "label" -> JsStr(e.label),
    "chargeKg" -> JsNum(Js.round(e.chargeKg, 2))
  )

  private def encodeStage(s: StageRow): JsValue = jo(
    "stage" -> JsNum(s.stage),
    "nominalDelayMs" -> JsNum(Js.round(s.nominalDelayMs, 1)),
    "toleranceMs" -> JsNum(Js.round(s.toleranceMs, 1)),
    "windowLowMs" -> JsNum(s.windowLowMs),
    "windowHighMs" -> JsNum(s.windowHighMs),
    "used" -> JsBool(s.used),
    "stageChargeKg" -> JsNum(s.stageChargeKg),
    "events" -> JsArr(s.events.map(encodeEvent))
  )

  private def encodeGroup(g: GroupReport): JsValue = jo(
    "groupId" -> JsStr(g.groupId),
    "stages" -> JsArr(g.stages.map(st => JsNum(st))),
    "merged" -> JsBool(g.merged),
    "nominalDelayMs" -> JsNum(Js.round(g.nominalDelayMs, 1)),
    "windowMs" -> JsArr(List(JsNum(g.windowLowMs), JsNum(g.windowHighMs))),
    "totalChargeKg" -> JsNum(Js.round(g.totalChargeKg, 2)),
    "eventKeys" -> JsArr(g.eventKeys.map(JsStr.apply))
  )

  private def encodeCheck(c: VibrationCheckRow): JsValue = jo(
    "groupId" -> JsStr(c.groupId),
    "stages" -> JsArr(c.stages.map(st => JsNum(st))),
    "receptorId" -> JsStr(c.receptorId),
    "receptorName" -> JsStr(c.receptorName),
    "kind" -> JsStr(c.kind),
    "totalChargeKg" -> JsNum(Js.round(c.totalChargeKg, 2)),
    "distanceM" -> JsNum(c.distanceM),
    "k" -> JsNum(c.k),
    "alpha" -> JsNum(c.alpha),
    "allowableChargeKg" -> JsNum(c.allowableChargeKg),
    "predictedVCmS" -> JsNum(c.predictedVCmS),
    "limitVCmS" -> JsNum(c.limitVCmS),
    "utilization" -> JsNum(c.utilization),
    "ok" -> JsBool(c.ok)
  )

  private def encodeDeckDelay(d: DeckDelayRow): JsValue = jo(
    "holeId" -> JsStr(d.holeId),
    "stages" -> JsArr(d.stages.map(st => JsNum(st))),
    "nominalGapsMs" -> JsArr(d.nominalGapsMs.map(JsNum.apply)),
    "requiredGapMs" -> JsNum(d.requiredGapMs),
    "ok" -> JsBool(d.ok),
    "windowsOverlap" -> JsBool(d.windowsOverlap)
  )

  private def encodeReceptorLimit(r: ReceptorLimitRow): JsValue = jo(
    "receptorId" -> JsStr(r.receptorId),
    "receptorName" -> JsStr(r.receptorName),
    "kind" -> JsStr(r.kind),
    "allowableVCmS" -> JsNum(r.allowableVCmS),
    "nearestDistanceM" -> JsNum(r.nearestDistanceM),
    "bindingLithology" -> JsStr(r.bindingLithology),
    "k" -> JsNum(r.k),
    "alpha" -> JsNum(r.alpha),
    "maxStageChargeKg" -> JsNum(r.maxStageChargeKg)
  )

  // ---------------- 解码 ----------------

  private def jo(pairs: (String, JsValue)*): JsObj = JsObj(pairs.toList)

  private def asObj(v: JsValue, ctx: String): JsObj = v match {
    case o: JsObj => o
    case _ => throw new ProtocolException(s"$ctx 必须是 JSON 对象")
  }

  private def needStr(o: JsObj, key: String, ctx: String): String =
    Js.str(o, key).filter(s => !s.isBlank).getOrElse(throw new ProtocolException(s"$ctx 缺少必填字符串字段 '$key'"))

  private def needNum(o: JsObj, key: String, ctx: String): Double =
    Js.num(o, key).getOrElse(throw new ProtocolException(s"$ctx 缺少必填数字字段 '$key'"))

  private def decodeRequest(v: JsValue): BlastRequest = {
    val root = asObj(v, "请求根对象")
    val project = Js.strOr(root, "project", "未命名爆破工程")
    val settings = decodeSettings(Js.obj(root, "settings"))
    val lithologies = decodeLithologies(Js.get(root, "lithologies"))
    val detonators = decodeDetonators(Js.arr(root, "detonators"))
    val holes = Js.arr(root, "holes") match {
      case None => throw new ProtocolException("请求缺少必填数组字段 'holes'（炮孔列表）")
      case Some(xs) if xs.isEmpty => throw new ProtocolException("'holes' 至少需要一个炮孔")
      case Some(xs) => xs.zipWithIndex.map { case (hv, i) => decodeHole(asObj(hv, s"holes[$i]"), i) }
    }
    val receptors = Js.arr(root, "receptors").getOrElse(Nil).zipWithIndex.map { case (rv, i) =>
      decodeReceptor(asObj(rv, s"receptors[$i]"), i)
    }
    val assignment = Js.arr(root, "assignment").getOrElse(Nil).zipWithIndex.map { case (av, i) =>
      decodeAssignmentItem(asObj(av, s"assignment[$i]"), i)
    }
    BlastRequest(project, holes, receptors, lithologies, detonators, settings, assignment)
  }

  private def decodeSettings(o: Option[JsObj]): Settings = o match {
    case None => Defaults.defaultSettings
    case Some(o) => Settings(
      holeDiameterMm = Js.dblOr(o, "holeDiameterMm", 140.0),
      explosiveDensityKgM3 = Js.dblOr(o, "explosiveDensityKgM3", 1150.0),
      patternDensityCoeff = Js.dblOr(o, "patternDensityCoeff", 1.25),
      defaultDeckIntervalM = Js.dblOr(o, "defaultDeckIntervalM", 2.0),
      minIntervalStemmingM = Js.dblOr(o, "minIntervalStemmingM", 1.5),
      minDeckDelayMs = Js.dblOr(o, "minDeckDelayMs", 25.0),
      distanceMode = Js.strOr(o, "distanceMode", "horizontal"),
      chargeSafetyFactor = Js.dblOr(o, "chargeSafetyFactor", 1.0),
      maxStageChargeKg = Js.num(o, "maxStageChargeKg")
    )
  }

  private def decodeLithologies(v: Option[JsValue]): Map[String, LithologyParams] = v match {
    case Some(o: JsObj) =>
      o.value.map { case (key, lv) =>
        val lo = asObj(lv, s"lithologies.$key")
        val base = Defaults.lithologyMap.getOrElse(key, Defaults.medium.copy(key = key, displayName = key))
        val p = base.copy(
          displayName = Js.str(lo, "displayName").getOrElse(base.displayName),
          powderFactorKgPerM3 = Js.num(lo, "powderFactorKgPerM3").getOrElse(base.powderFactorKgPerM3),
          k = Js.num(lo, "k").getOrElse(base.k),
          alpha = Js.num(lo, "alpha").getOrElse(base.alpha),
          stemmingCoeff = Js.num(lo, "stemmingCoeff").getOrElse(base.stemmingCoeff),
          diamStemmingFactor = Js.num(lo, "diamStemmingFactor").getOrElse(base.diamStemmingFactor)
        )
        key -> p
      }.toMap
    case _ => Map.empty
  }

  private def decodeDetonators(v: Option[List[JsValue]]): List[DetonatorStage] = v match {
    case None => Defaults.standardDetonators
    case Some(xs) if xs.isEmpty => Defaults.standardDetonators
    case Some(xs) =>
      xs.zipWithIndex.map { case (dv, i) =>
        val d = asObj(dv, s"detonators[$i]")
        val stage = Js.int(d, "stage").getOrElse(throw new ProtocolException(s"detonators[$i] 缺少整数字段 'stage'"))
        DetonatorStage(
          stage = stage,
          nominalDelayMs = Js.num(d, "nominalDelayMs").getOrElse(stage * 25.0),
          toleranceMs = Js.num(d, "toleranceMs").getOrElse(0.0)
        )
      }.sortBy(_.stage)
  }

  private def decodeHole(o: JsObj, index: Int): HoleInput = {
    val ctx = s"holes[$index]"
    val decks = Js.arr(o, "decks").getOrElse(Nil).zipWithIndex.map { case (dv, di) =>
      val d = asObj(dv, s"$ctx.decks[$di]")
      DeckSpec(
        id = Js.str(d, "id"),
        chargeFraction = Js.dblOr(d, "chargeFraction", 1.0),
        label = Js.str(d, "label"),
        intervalStemmingM = Js.num(d, "intervalStemmingM")
      )
    }
    HoleInput(
      id = needStr(o, "id", ctx),
      depthM = needNum(o, "depthM", ctx),
      spacingM = needNum(o, "spacingM", ctx),
      lithology = needStr(o, "lithology", ctx),
      x = Js.dblOr(o, "x", 0.0),
      y = Js.dblOr(o, "y", 0.0),
      diameterMm = Js.num(o, "diameterMm"),
      burdenM = Js.num(o, "burdenM"),
      initOrder = Js.int(o, "initOrder"),
      decks = decks
    )
  }

  private def decodeReceptor(o: JsObj, index: Int): Receptor = {
    val ctx = s"receptors[$index]"
    Receptor(
      id = needStr(o, "id", ctx),
      name = Js.strOr(o, "name", s"保护对象${index + 1}"),
      kind = Js.strOr(o, "kind", "other"),
      allowableVCmS = needNum(o, "allowableVCmS", ctx),
      x = Js.num(o, "x"),
      y = Js.num(o, "y"),
      distanceM = Js.num(o, "distanceM"),
      k = Js.num(o, "k"),
      alpha = Js.num(o, "alpha")
    )
  }

  private def decodeAssignmentItem(o: JsObj, index: Int): AssignmentItem = {
    val ctx = s"assignment[$index]"
    AssignmentItem(
      holeId = needStr(o, "holeId", ctx),
      deckId = Js.str(o, "deckId"),
      stage = Js.int(o, "stage").getOrElse(throw new ProtocolException(s"$ctx 缺少整数字段 'stage'"))
    )
  }
}
