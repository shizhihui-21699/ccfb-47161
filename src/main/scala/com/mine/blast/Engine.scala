package com.mine.blast

import com.mine.blast.Domain._
import com.mine.blast.json.Js

import scala.collection.mutable.ListBuffer
import scala.math.{cbrt, max, min, pow, sqrt}

/**
 * 校核引擎：全部为纯函数（输入请求，输出计算结果），不做 IO。
 *
 * 计算链条：
 *   孔网参数 + 岩性单耗
 *     -> 每孔设计药量 Q = q · a · W · L
 *     -> 装药柱长度 lc = Q / (ρ · π d²/4)
 *     -> 顶部堵塞长度 lt = L − Σlc − Σ层间堵塞
 *     -> 要求堵塞 lr = max(kc·W, kd·d)，不足即冲孔/飞石风险
 *   炮孔分层 -> 发火事件（孔 × 层）
 *   雷管段别名义延时 + 误差窗口 -> 窗口叠合的等效同段分组
 *   萨道夫斯基 v = K·(Q^(1/3)/R)^α
 *     -> 反推单段最大药量 Qmax = R³·(v[ ]/K)^(3/α)
 *     -> 每个等效同段组总药量逐保护对象校核
 *   自动分配：按起爆顺序贪心选择“最早且当前校核可行”的段别
 */
object Engine {
  private val Eps = 1e-6

  // ================= 装药与堵塞 =================

  def designHoles(req: BlastRequest): List[HoleDesign] =
    req.holes.zipWithIndex.map { case (h, _) => designHole(h, req) }

  def designHole(h: HoleInput, req: BlastRequest): HoleDesign = {
    val s = req.settings
    val issues = ListBuffer[Issue]()

    val diameterM: Double = h.diameterMm.map(_ / 1000.0).getOrElse(s.holeDiameterMm / 1000.0)
    val burdenM: Double = h.burdenM.getOrElse(h.spacingM / s.patternDensityCoeff)
    val (litho, lithoKnown) = Defaults.resolveLithology(h.lithology, req.lithologies)

    if (h.id.isBlank) issues += Issue("HOLE_ID_EMPTY", "blocker", h.id, "存在没有 id 的炮孔")
    if (h.depthM <= 0) issues += Issue("HOLE_DEPTH_INVALID", "blocker", h.id, s"孔深必须为正数，实际为 ${h.depthM} m")
    if (h.spacingM <= 0) issues += Issue("HOLE_SPACING_INVALID", "blocker", h.id, s"孔距必须为正数，实际为 ${h.spacingM} m")
    if (diameterM <= 0) issues += Issue("HOLE_DIAMETER_INVALID", "blocker", h.id, s"孔径必须为正数，实际为 ${diameterM * 1000} mm")
    if (burdenM <= 0) issues += Issue("HOLE_BURDEN_INVALID", "blocker", h.id, s"抵抗线/排距必须为正数，实际为 ${burdenM} m")
    if (!lithoKnown)
      issues += Issue("LITHOLOGY_DEFAULTED", "warning", h.id,
        s"岩性 '${h.lithology}' 未在经验表中找到，已按缺省中硬岩参数 (K=${litho.k}, α=${litho.alpha}, q=${litho.powderFactorKgPerM3}) 取值，建议在 lithologies 中显式给出")

    val volumeM3: Double = h.spacingM * burdenM * h.depthM
    val designChargeKg: Double = litho.powderFactorKgPerM3 * volumeM3
    val chargeAreaM2: Double = math.Pi * diameterM * diameterM / 4.0
    val kgPerMeter: Double = s.explosiveDensityKgM3 * chargeAreaM2

    // 分层规格：缺省为单层；比例归一化
    val rawSpecs: List[DeckSpec] =
      if (h.decks.isEmpty) List(DeckSpec(id = Some(s"${h.id}-D1"), chargeFraction = 1.0, label = Some("主装药")))
      else h.decks
    val fracSum = rawSpecs.map(_.chargeFraction).sum
    val specs: List[DeckSpec] =
      if (fracSum > 0 && math.abs(fracSum - 1.0) > 1e-6) {
        issues += Issue("DECK_FRACTION_NORMALIZED", "warning", h.id,
          s"各分层装药比例之和为 ${Js.round(fracSum, 4)}，已按比例归一化到 1",
          Map("fractionSum" -> Js.round(fracSum, 4)))
        rawSpecs.map(d => d.copy(chargeFraction = d.chargeFraction / fracSum))
      } else rawSpecs

    // 自下而上铺设：计算各层装药柱长度与装药中心深度
    val decksBuf = ListBuffer[DeckCharge]()
    var depthCursor = h.depthM
    specs.zipWithIndex.foreach { case (d, i) =>
      val deckId = d.id.getOrElse(s"${h.id}-D${i + 1}")
      val chargeKg = designChargeKg * d.chargeFraction
      val columnM = if (kgPerMeter > 0) chargeKg / kgPerMeter else 0.0
      val midDepth = depthCursor - columnM / 2.0
      decksBuf += DeckCharge(
        holeId = h.id,
        deckId = deckId,
        label = d.label.getOrElse(s"第${i + 1}层"),
        deckOrder = i,
        fraction = d.chargeFraction,
        chargeKg = chargeKg,
        chargeColumnM = columnM,
        depthMidM = midDepth,
        intervalStemmingM = d.intervalStemmingM.getOrElse(s.defaultDeckIntervalM)
      )
      depthCursor -= columnM
      if (i < specs.size - 1) depthCursor -= math.max(0.0, d.intervalStemmingM.getOrElse(s.defaultDeckIntervalM))
    }
    val decks = decksBuf.toList

    val totalChargeColumn = decks.map(_.chargeColumnM).sum
    val intervalTotal = (0 until decks.size - 1).map(i => math.max(0.0, decks(i).intervalStemmingM)).sum
    val topStemming = h.depthM - totalChargeColumn - intervalTotal
    val requiredStemming = math.max(
      litho.stemmingCoeff * burdenM,
      litho.diamStemmingFactor * diameterM
    )
    val margin = topStemming - requiredStemming
    val stemmingOk = topStemming >= requiredStemming - Eps && topStemming >= -Eps

    if (topStemming < -Eps) {
      issues += Issue("HOLE_LENGTH_EXCEEDED", "blocker", h.id,
        s"孔深 ${Js.round(h.depthM, 2)} m 不足以容纳装药柱 ${Js.round(totalChargeColumn, 2)} m 与层间堵塞 ${Js.round(intervalTotal, 2)} m，缺口 ${Js.round(-topStemming, 2)} m；需加深孔、减小药量或减少分层",
        Map("holeDepthM" -> h.depthM, "chargeColumnM" -> Js.round(totalChargeColumn, 2), "deficitM" -> Js.round(-topStemming, 2)))
    } else if (!stemmingOk) {
      issues += Issue("STEMMING_INSUFFICIENT", "blocker", h.id,
        s"顶部堵塞长度 ${Js.round(topStemming, 2)} m 小于经验最小值 ${Js.round(requiredStemming, 2)} m（抵抗线 ${Js.round(burdenM, 2)} m × ${litho.stemmingCoeff} 与 ${litho.diamStemmingFactor}×孔径 ${Js.round(diameterM * 1000, 0)} mm 取大），存在冲孔、飞石风险",
        Map("actualStemmingM" -> Js.round(topStemming, 2), "requiredStemmingM" -> Js.round(requiredStemming, 2),
          "marginM" -> Js.round(margin, 2), "designChargeKg" -> Js.round(designChargeKg, 1)))
    }

    (0 until decks.size - 1).foreach { i =>
      val iv = decks(i).intervalStemmingM
      if (iv < s.minIntervalStemmingM - Eps)
        issues += Issue("DECK_INTERVAL_SHORT", "warning", h.id,
          s"第 ${i + 1} 层与第 ${i + 2} 层之间间隔堵塞仅 ${Js.round(iv, 2)} m，小于建议最小值 ${s.minIntervalStemmingM} m，分层间可能相互影响")
    }

    val maxChargeForStemming = math.max(0.0,
      s.explosiveDensityKgM3 * chargeAreaM2 * (h.depthM - intervalTotal - requiredStemming))

    HoleDesign(
      hole = h,
      lithology = litho,
      lithologyKnown = lithoKnown,
      diameterM = diameterM,
      burdenM = burdenM,
      rockVolumeM3 = volumeM3,
      designChargeKg = designChargeKg,
      decks = decks,
      totalChargeColumnM = totalChargeColumn,
      intervalStemmingTotalM = intervalTotal,
      topStemmingM = topStemming,
      requiredStemmingM = requiredStemming,
      stemmingOk = stemmingOk,
      stemmingMarginM = margin,
      maxChargeForStemmingKg = maxChargeForStemming,
      issues = issues.toList
    )
  }

  // ================= 发火事件 =================

  def toEvents(designs: List[HoleDesign]): List[FiringEvent] =
    designs.zipWithIndex.flatMap { case (hd, idx) =>
      hd.decks.map { d =>
        FiringEvent(
          key = s"${hd.hole.id}#${d.deckId}",
          holeId = hd.hole.id,
          deckId = d.deckId,
          label = d.label,
          chargeKg = d.chargeKg,
          x = hd.hole.x,
          y = hd.hole.y,
          depthMidM = d.depthMidM,
          lithology = hd.lithology,
          holeSeq = hd.hole.initOrder.getOrElse(idx),
          deckOrder = d.deckOrder
        )
      }
    }

  // ================= 振动公式 =================

  /** 萨道夫斯基正算：v = K·(Q^(1/3)/R)^α，返回 cm/s。 */
  def predictVelocity(chargeKg: Double, distanceM: Double, k: Double, alpha: Double): Double =
    k * pow(cbrt(chargeKg) / distanceM, alpha)

  /** 按限值反推单段最大药量：Qmax = R³·(v[ ]/K)^(3/α)，单位 kg。 */
  def maxChargeByVibration(distanceM: Double, limitVCmS: Double, k: Double, alpha: Double): Double =
    distanceM * distanceM * distanceM * pow(limitVCmS / k, 3.0 / alpha)

  /** 发火事件到保护对象的距离；保护对象显式给 distanceM 时全局采用。 */
  def distance(event: FiringEvent, receptor: Receptor, mode: String): Double =
    receptor.distanceM match {
      case Some(d) => d
      case None =>
        val rx = receptor.x.getOrElse(0.0)
        val ry = receptor.y.getOrElse(0.0)
        val dx = event.x - rx
        val dy = event.y - ry
        val horizontal = sqrt(dx * dx + dy * dy)
        if (mode == "3d") sqrt(horizontal * horizontal + event.depthMidM * event.depthMidM)
        else horizontal
    }

  /** 炮孔（孔口平面）到保护对象的水平距离，用于限值表。 */
  def holeDistance(h: HoleInput, r: Receptor): Double =
    r.distanceM match {
      case Some(d) => d
      case None =>
        val dx = h.x - r.x.getOrElse(0.0)
        val dy = h.y - r.y.getOrElse(0.0)
        sqrt(dx * dx + dy * dy)
    }

  // ================= 延时叠合分组 =================

  def stageTableOf(req: BlastRequest): Map[Int, DetonatorStage] =
    req.detonators.map(d => d.stage -> d).toMap

  def fallbackStage(stage: Int): DetonatorStage =
    DetonatorStage(stage = stage, nominalDelayMs = stage * 25.0, toleranceMs = 0.0)

  /**
   * 按各段雷管的实际发火时间窗口 [nominal-tol, nominal+tol] 做区间并集：
   * 窗口相交（或相切）的不同段别会“叠成同一段”，其药量必须合并校核。
   */
  def buildGroups(
      events: List[FiringEvent],
      assignment: Map[String, Int],
      table: Map[Int, DetonatorStage]
  ): List[TimingGroup] = {
    val assigned = events.filter(e => assignment.contains(e.key))
    val byStage: Map[Int, List[FiringEvent]] =
      assigned.groupBy(e => assignment(e.key)).view.mapValues(_.toList).toMap

    val intervals: List[(Int, Double, Double, Double)] =
      byStage.keys.toList.map { st =>
        val d = table.getOrElse(st, fallbackStage(st))
        (st, d.nominalDelayMs, d.nominalDelayMs - d.toleranceMs, d.nominalDelayMs + d.toleranceMs)
      }.sortBy(_._3)

    val mergedStageLists = ListBuffer[List[Int]]()
    var current: List[Int] = Nil
    var currentHi = Double.NegativeInfinity
    intervals.foreach { case (st, _, lo, hi) =>
      if (current.isEmpty) {
        current = List(st)
        currentHi = hi
      } else if (lo <= currentHi + Eps) {
        current = current :+ st
        currentHi = max(currentHi, hi)
      } else {
        mergedStageLists += current
        current = List(st)
        currentHi = hi
      }
    }
    if (current.nonEmpty) mergedStageLists += current

    val rawGroups = mergedStageLists.toList.map { stages =>
      val evs = stages.flatMap(st => byStage.getOrElse(st, Nil))
      val delays = stages.map(st => table.get(st).map(_.nominalDelayMs).getOrElse(st * 25.0))
      val los = stages.map(st => { val d = table.getOrElse(st, fallbackStage(st)); d.nominalDelayMs - d.toleranceMs })
      val his = stages.map(st => { val d = table.getOrElse(st, fallbackStage(st)); d.nominalDelayMs + d.toleranceMs })
      TimingGroup(
        groupId = "",
        stageRefs = stages.sorted,
        merged = stages.size > 1,
        nominalDelayMs = delays.min,
        windowLowMs = los.min,
        windowHighMs = his.max,
        eventKeys = evs.map(_.key),
        totalChargeKg = evs.map(_.chargeKg).sum
      )
    }
    rawGroups.sortBy(_.nominalDelayMs).zipWithIndex.map { case (g, i) => g.copy(groupId = s"G${i + 1}") }
  }

  /** 一个等效同段组对全部保护对象的振动校核。 */
  def checkGroup(
      group: TimingGroup,
      eventById: Map[String, FiringEvent],
      req: BlastRequest
  ): List[VibrationCheckRow] =
    req.receptors.map { r =>
      val perEvent = group.eventKeys.flatMap { key =>
        eventById.get(key).map { e =>
          val rDist = distance(e, r, req.settings.distanceMode)
          val kk = r.k.getOrElse(e.lithology.k)
          val aa = r.alpha.getOrElse(e.lithology.alpha)
          val capRaw = maxChargeByVibration(rDist, r.allowableVCmS, kk, aa)
          (e, rDist, kk, aa, capRaw)
        }
      }
      // 请求校验已保证距离可解析；兜底防止异常输入
      val binding = perEvent.minByOption(_._5).getOrElse {
        throw new IllegalStateException(s"组 ${group.groupId} 没有可校核的发火事件")
      }
      val allowable = binding._5 / req.settings.chargeSafetyFactor
      val utilization = group.totalChargeKg / allowable
      val predicted = predictVelocity(group.totalChargeKg, binding._2, binding._3, binding._4)
      VibrationCheckRow(
        groupId = group.groupId,
        stages = group.stageRefs,
        receptorId = r.id,
        receptorName = r.name,
        kind = r.kind,
        totalChargeKg = group.totalChargeKg,
        distanceM = Js.round(binding._2, 2),
        k = Js.round(binding._3, 2),
        alpha = Js.round(binding._4, 3),
        allowableChargeKg = Js.round(allowable, 1),
        predictedVCmS = Js.round(predicted, 3),
        limitVCmS = r.allowableVCmS,
        utilization = Js.round(utilization, 3),
        ok = utilization <= 1.0 + 1e-6
      )
    }

  /** 每个保护对象的保守单段药量限值：取全部炮孔中反推值的最小值。 */
  def receptorLimitRows(req: BlastRequest, designs: List[HoleDesign]): List[ReceptorLimitRow] =
    req.receptors.map { r =>
      val perHole = designs.map { hd =>
        val R = holeDistance(hd.hole, r)
        val kk = r.k.getOrElse(hd.lithology.k)
        val aa = r.alpha.getOrElse(hd.lithology.alpha)
        val cap = maxChargeByVibration(R, r.allowableVCmS, kk, aa) / req.settings.chargeSafetyFactor
        (R, hd.lithology.displayName, kk, aa, cap)
      }
      val b = perHole.minBy(_._5)
      ReceptorLimitRow(
        receptorId = r.id,
        receptorName = r.name,
        kind = r.kind,
        allowableVCmS = r.allowableVCmS,
        nearestDistanceM = Js.round(b._1, 2),
        bindingLithology = b._2,
        k = Js.round(b._3, 2),
        alpha = Js.round(b._4, 3),
        maxStageChargeKg = Js.round(b._5, 1)
      )
    }

  /** 孔内分层延时校核。 */
  def deckDelayRows(
      designs: List[HoleDesign],
      assignment: Map[String, Int],
      table: Map[Int, DetonatorStage],
      minGapMs: Double
  ): List[DeckDelayRow] =
    designs.filter(_.decks.size > 1).map { hd =>
      val stages = hd.decks.map(d => assignment.getOrElse(s"${hd.hole.id}#${d.deckId}", 0))
      val delays = stages.map(st => table.get(st).map(_.nominalDelayMs).getOrElse(st * 25.0))
      val gaps = delays.sliding(2).map(p => Js.round(p(1) - p(0), 2)).toList
      val gapOk = gaps.forall(g => g >= minGapMs - Eps) && (delays.last - delays.head) >= minGapMs - Eps

      val overlap = hd.decks.zip(stages).sliding(2).exists { pair =>
        val (d1, s1) = pair(0)
        val (_, s2) = pair(1)
        val i1 = table.getOrElse(s1, fallbackStage(s1))
        val i2 = table.getOrElse(s2, fallbackStage(s2))
        val lo = max(i1.nominalDelayMs - i1.toleranceMs, i2.nominalDelayMs - i2.toleranceMs)
        val hi = min(i1.nominalDelayMs + i1.toleranceMs, i2.nominalDelayMs + i2.toleranceMs)
        lo <= hi + Eps
      }
      DeckDelayRow(
        holeId = hd.hole.id,
        stages = stages,
        nominalGapsMs = gaps,
        requiredGapMs = minGapMs,
        ok = gapOk,
        windowsOverlap = overlap
      )
    }

  // ================= 自动段别分配 =================

  /**
   * 贪心分配：事件按起爆顺序（initOrder，缺省输入顺序；同孔自下而上）排列，
   * 每个事件从满足“顺序单调 + 同孔分层最小延时”的最早段别开始试，
   * 选第一个使全部振动校核通过的段别；都不满足时选利用率最紧的段别做最佳努力放置，
   * 并登记 NO_FEASIBLE_STAGE，最终报告仍会给出完整超限明细。
   *
   * @param locked 人工已指定的 key -> stage（允许只锁定部分事件）
   */
  def assignEvents(
      events: List[FiringEvent],
      req: BlastRequest,
      locked: Map[String, Int]
  ): (Map[String, Int], List[Issue]) = {
    val table = stageTableOf(req)
    val ordered = events.sortBy(e => (e.holeSeq, e.deckOrder))
    val assign = scala.collection.mutable.Map[String, Int]()
    locked.foreach { case (k, st) =>
      // 人工锁定的段别原样保留（即使段别表中没有，buildGroups 也有兜底时序并由报告报错）
      if (events.exists(_.key == k)) assign(k) = st
    }
    val placementIssues = ListBuffer[Issue]()
    var prevStage: Option[Int] = None

    def checksFor(a: Map[String, Int]): List[VibrationCheckRow] = {
      val groups = buildGroups(events, a, table)
      val byId = events.map(e => e.key -> e).toMap
      groups.flatMap(g => checkGroup(g, byId, req))
    }

    def stageCapOk(a: Map[String, Int]): Boolean =
      req.settings.maxStageChargeKg match {
        case None => true
        case Some(cap) =>
          a.groupBy(_._2).forall { case (_, kvs) =>
            val q = kvs.keys.flatMap(k => events.find(_.key == k)).map(_.chargeKg).sum
            q <= cap + Eps
          }
      }

    ordered.foreach { e =>
      if (assign.contains(e.key)) {
        prevStage = assign.get(e.key)
      } else {
        val seqBound = prevStage.flatMap(table.get).map(_.nominalDelayMs)
        val deckBounds = events
          .filter(o => o.holeId == e.holeId && o.deckOrder < e.deckOrder)
          .flatMap(o => assign.get(o.key))
          .flatMap(st => table.get(st))
          .map(_.nominalDelayMs + req.settings.minDeckDelayMs)
        val lowerDelay = (seqBound.toList ++ deckBounds).maxOption.getOrElse(Double.NegativeInfinity)

        val candidates = req.detonators
          .sortBy(_.nominalDelayMs)
          .filter(d => d.nominalDelayMs + Eps >= lowerDelay)

        def feasible(st: Int): Boolean = {
          val trial = assign.toMap + (e.key -> st)
          checksFor(trial).forall(_.ok) && stageCapOk(trial)
        }

        if (candidates.isEmpty) {
          val last = req.detonators.maxByOption(_.nominalDelayMs).map(_.stage).getOrElse(1)
          assign(e.key) = last
          placementIssues += Issue("NO_FEASIBLE_STAGE", "blocker", e.key,
            s"${e.holeId}/${e.deckId} 的分层/顺序延时要求超过现有雷管最大段别，已放到最后一段 ${last}，需增加高段别雷管或调整分层")
        } else {
          candidates.find(d => feasible(d.stage)) match {
            case Some(chosen) =>
              assign(e.key) = chosen.stage
            case None =>
              val scored = candidates.map { d =>
                val trial = assign.toMap + (e.key -> d.stage)
                val maxUtil = checksFor(trial).map(_.utilization).maxOption.getOrElse(0.0)
                (d.stage, maxUtil)
              }
              val bestStage = scored.minBy(_._2)._1
              val bestUtil = scored.map(_._2).min
              assign(e.key) = bestStage
              placementIssues += Issue("NO_FEASIBLE_STAGE", "blocker", e.key,
                s"自动分配未能为 ${e.holeId} 的 ${e.label}(${e.deckId}) 找到满足振动限值的段别（最紧利用率 ${Js.round(bestUtil, 2)}）；已按最接近可行的段别 ${bestStage} 放置，请人工调整段别/药量或孔网",
                Map("maxUtilization" -> Js.round(bestUtil, 3), "chosenStage" -> bestStage.toDouble))
          }
        }
        prevStage = assign.get(e.key)
      }
    }
    (assign.toMap, placementIssues.toList)
  }

  /** 由最终分配生成段别行（含未使用段别，便于设计书列网）。 */
  def stageRows(
      events: List[FiringEvent],
      assignment: Map[String, Int],
      table: Map[Int, DetonatorStage]
  ): List[StageRow] =
    table.values.toList.sortBy(_.stage).map { d =>
      val evs = events.filter(e => assignment.get(e.key).contains(d.stage))
      StageRow(
        stage = d.stage,
        nominalDelayMs = d.nominalDelayMs,
        toleranceMs = d.toleranceMs,
        windowLowMs = Js.round(d.nominalDelayMs - d.toleranceMs, 2),
        windowHighMs = Js.round(d.nominalDelayMs + d.toleranceMs, 2),
        used = evs.nonEmpty,
        stageChargeKg = Js.round(evs.map(_.chargeKg).sum, 2),
        events = evs.map(e => EventRow(e.holeId, e.deckId, e.label, Js.round(e.chargeKg, 2)))
      )
    }
}
