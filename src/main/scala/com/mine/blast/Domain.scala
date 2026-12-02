package com.mine.blast

/**
 * 领域模型：爆破设计校核服务的输入、计算中间结果与报告结构。
 *
 * 单位约定（全服务统一）：
 *  - 长度：米 m（孔径输入为毫米 mm，内部换算）
 *  - 药量：千克 kg
 *  - 振动速度：厘米/秒 cm/s（萨道夫斯基公式的标准单位制）
 *  - 时间/延时：毫秒 ms
 *  - 坐标：米 m，平面坐标 x/y 为炮孔孔口与保护对象的测量坐标
 */
object Domain {

  // ---------------- 输入模型 ----------------

  /** 岩性经验参数：炸药单耗 + 萨道夫斯基衰减系数 + 堵塞经验系数。 */
  case class LithologyParams(
      key: String,
      displayName: String,
      powderFactorKgPerM3: Double, // 单位炸药消耗量 q (kg/m³)
      k: Double,                  // 萨道夫斯基系数 K
      alpha: Double,              // 萨道夫斯基衰减指数 α
      stemmingCoeff: Double = 0.8,    // 要求堵塞长度 = stemmingCoeff * 抵抗线 W
      diamStemmingFactor: Double = 25.0, // 要求堵塞长度 >= diamStemmingFactor * 孔径 d
      aliases: List[String] = Nil
  )

  /** 孔内分层装药的一层；decks 列表按“自下而上”顺序给出。 */
  case class DeckSpec(
      id: Option[String] = None,          // 层标识；缺省为 <holeId>-D<序号>
      chargeFraction: Double = 1.0,      // 该层占整孔设计药量的比例（各层之和应≈1）
      label: Option[String] = None,      // 如 “下层”/“上层”
      intervalStemmingM: Option[Double] = None // 该层上方的间隔堵塞长度（顶层忽略）
  )

  /** 单个炮孔输入：孔深、孔距、岩性是任务规定的三项核心输入。 */
  case class HoleInput(
      id: String,
      depthM: Double,           // 孔深 L (m)，含超深（按设计钻孔深度计）
      spacingM: Double,          // 孔距 a (m)，同排相邻孔间距
      lithology: String,         // 岩性 key 或中文名
      x: Double = 0.0,           // 孔口平面坐标
      y: Double = 0.0,
      diameterMm: Option[Double] = None,  // 缺省取 settings.holeDiameterMm
      burdenM: Option[Double] = None,     // 排距/底盘抵抗线 W；缺省 = 孔距 / patternDensityCoeff
      initOrder: Option[Int] = None,      // 起爆顺序偏好（越小越先）；缺省为输入顺序
      decks: List[DeckSpec] = Nil          // 空 = 单层连续装药
  )

  /** 保护对象：村庄、水塘（堤坝/养殖区等）或其他构筑物，带振动速度限值。 */
  case class Receptor(
      id: String,
      name: String,
      kind: String,                    // village / pond / structure / other
      allowableVCmS: Double,           // 安全允许质点振动速度 [v] (cm/s)
      x: Option[Double] = None,
      y: Option[Double] = None,
      distanceM: Option[Double] = None,// 显式距离（距爆区中心）；给了坐标则按孔位逐孔计算
      k: Option[Double] = None,        // 可覆盖岩性衰减系数（如按传播路径地质取参）
      alpha: Option[Double] = None
  )

  /** 雷管段别：名义延期与延期误差（实际发火区间 [nominal-tol, nominal+tol]）。 */
  case class DetonatorStage(
      stage: Int,
      nominalDelayMs: Double,
      toleranceMs: Double
  )

  /** 人工指定的段别分配（校核既有网路时使用；也可只给一部分，其余由算法补配）。 */
  case class AssignmentItem(
      holeId: String,
      deckId: Option[String], // 单分层孔可省略；分层孔必须指定
      stage: Int
  )

  case class Settings(
      holeDiameterMm: Double = 140.0,
      explosiveDensityKgM3: Double = 1150.0, // 乳化炸药密度 ρ (kg/m³)
      patternDensityCoeff: Double = 1.25,     // 密集系数 m=a/W，缺省 W=a/m
      defaultDeckIntervalM: Double = 2.0,     // 分层间默认间隔堵塞长度
      minIntervalStemmingM: Double = 1.5,     // 分层间隔堵塞最小长度
      minDeckDelayMs: Double = 25.0,          // 同孔上下层最小名义延时差
      distanceMode: String = "horizontal",    // horizontal | 3d
      chargeSafetyFactor: Double = 1.0,        // 反推药量再除以该系数（工程裕度）
      maxStageChargeKg: Option[Double] = None // 全局单段药量硬上限（可选）
  )

  case class BlastRequest(
      project: String,
      holes: List[HoleInput],
      receptors: List[Receptor],
      lithologies: Map[String, LithologyParams],
      detonators: List[DetonatorStage],
      settings: Settings,
      assignment: List[AssignmentItem]
  )

  // ---------------- 计算中间模型 ----------------

  /** 单分层装药的设计结果。 */
  case class DeckCharge(
      holeId: String,
      deckId: String,
      label: String,
      deckOrder: Int,            // 自下而上 0..n-1，也是孔内起爆先后的默认顺序
      fraction: Double,
      chargeKg: Double,
      chargeColumnM: Double,     // 该层装药柱长度
      depthMidM: Double,         // 装药中心距孔口深度（用于 3D 距离）
      intervalStemmingM: Double  // 该层上方间隔堵塞长度（顶层为 0 语义不使用）
  )

  case class HoleDesign(
      hole: HoleInput,
      lithology: LithologyParams,
      lithologyKnown: Boolean,
      diameterM: Double,
      burdenM: Double,
      rockVolumeM3: Double,
      designChargeKg: Double,
      decks: List[DeckCharge],
      totalChargeColumnM: Double,
      intervalStemmingTotalM: Double,
      topStemmingM: Double,            // 按设计药量实际留下的顶部堵塞长度
      requiredStemmingM: Double,        // 经验最小堵塞长度
      stemmingOk: Boolean,
      stemmingMarginM: Double,
      maxChargeForStemmingKg: Double,    // 满足最小堵塞时孔内容许的最大药量
      issues: List[Issue] = Nil
  )

  /** 进入起爆网路的最小装药单元（一个孔的一个分层 = 一个发火事件）。 */
  case class FiringEvent(
      key: String,               // <holeId>#<deckId>
      holeId: String,
      deckId: String,
      label: String,
      chargeKg: Double,
      x: Double,
      y: Double,
      depthMidM: Double,
      lithology: LithologyParams,
      holeSeq: Int,              // 起爆顺序序号
      deckOrder: Int
  )

  /** 延时窗口相互叠合而合并的“等效同段”分组。 */
  case class TimingGroup(
      groupId: String,
      stageRefs: List[Int],              // 合并进来的雷管段别（按名义延时排序）
      merged: Boolean,                   // 是否由多个段别因误差窗口叠合而成
      nominalDelayMs: Double,            // 组内最早名义延时
      windowLowMs: Double,
      windowHighMs: Double,
      eventKeys: List[String],
      totalChargeKg: Double
  )

  case class Issue(
      code: String,               // 机器可读代码
      severity: String,           // blocker | warning | info
      target: String,             // 关联对象 id
      message: String,            // 中文说明
      details: Map[String, Double] = Map.empty
  )

  // ---------------- 报告模型 ----------------

  case class DeckReport(
      deckId: String, label: String, fraction: Double,
      chargeKg: Double, chargeColumnM: Double, depthMidM: Double, intervalStemmingM: Double
  )

  case class HoleReport(
      holeId: String, lithology: String, lithologyDisplayName: String,
      diameterMm: Double, spacingM: Double, burdenM: Double, depthM: Double,
      x: Double, y: Double,
      rockVolumeM3: Double, powderFactorKgPerM3: Double,
      designChargeKg: Double, totalChargeColumnM: Double,
      topStemmingM: Double, requiredStemmingM: Double, stemmingMarginM: Double,
      stemmingOk: Boolean, maxChargeForStemmingKg: Double,
      decks: List[DeckReport], issues: List[Issue]
  )

  case class EventRow(holeId: String, deckId: String, label: String, chargeKg: Double)

  case class StageRow(
      stage: Int, nominalDelayMs: Double, toleranceMs: Double,
      windowLowMs: Double, windowHighMs: Double,
      used: Boolean, stageChargeKg: Double, events: List[EventRow]
  )

  case class GroupReport(
      groupId: String, stages: List[Int], merged: Boolean,
      nominalDelayMs: Double, windowLowMs: Double, windowHighMs: Double,
      totalChargeKg: Double, eventKeys: List[String]
  )

  case class VibrationCheckRow(
      groupId: String,
      stages: List[Int],
      receptorId: String, receptorName: String, kind: String,
      totalChargeKg: Double,
      distanceM: Double, k: Double, alpha: Double,
      allowableChargeKg: Double, predictedVCmS: Double,
      limitVCmS: Double, utilization: Double, ok: Boolean
  )

  case class DeckDelayRow(
      holeId: String, stages: List[Int], nominalGapsMs: List[Double],
      requiredGapMs: Double, ok: Boolean, windowsOverlap: Boolean
  )

  /** 保护对象的“按距离反推最大单段药量”限值表（全爆区保守口径）。 */
  case class ReceptorLimitRow(
      receptorId: String, receptorName: String, kind: String, allowableVCmS: Double,
      nearestDistanceM: Double, bindingLithology: String, k: Double, alpha: Double,
      maxStageChargeKg: Double
  )

  case class ReportSummary(
      holeCount: Int, deckEventCount: Int, receptorCount: Int,
      usedStageCount: Int, groupCount: Int, mergedGroupCount: Int,
      totalChargeKg: Double, maxStageChargeKg: Double,
      blockerCount: Int, warningCount: Int, infoCount: Int
  )

  case class Report(
      project: String,
      generatedAt: String,
      status: String,                 // PASS | FAIL
      assignmentGenerated: Boolean,
      summary: ReportSummary,
      vibrationLimits: List[ReceptorLimitRow],
      holes: List[HoleReport],
      stages: List[StageRow],
      groups: List[GroupReport],
      vibrationChecks: List[VibrationCheckRow],
      deckDelays: List[DeckDelayRow],
      issues: List[Issue],
      recommendations: List[String]
  )
}
