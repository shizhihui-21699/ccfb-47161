package com.mine.blast

import com.mine.blast.Domain._

/**
 * 经验默认参数。
 *
 * 振动衰减采用《爆破安全规程》(GB 6722) 萨道夫斯基公式
 *   v = K · (Q^(1/3) / R)^α
 * 中按岩性取 K、α 的经验区间中值；炸药单耗 q 为露天深孔/浅孔台阶爆破常见经验值。
 * 所有数值都可在请求 JSON 的 `lithologies` 中按 key 覆盖，工程上应以现场爆破
 * 振动监测回归得到的 K、α 为准。
 *
 * 雷管段别与延期时间取国产毫秒延期雷管常用系列；toleranceMs 为延期误差的
 * 保守半宽，实际应以厂家说明书/进场检验的延期范围替换。
 */
object Defaults {

  val medium: LithologyParams =
    LithologyParams(
      key = "medium",
      displayName = "中硬岩（缺省）",
      powderFactorKgPerM3 = 0.40,
      k = 200.0,
      alpha = 1.70,
      stemmingCoeff = 0.80,
      diamStemmingFactor = 25.0,
      aliases = List("中硬岩", "岩石", "岩", "default", "unknown")
    )

  val lithologyTable: List[LithologyParams] = List(
    LithologyParams("granite", "花岗岩（坚硬）", 0.50, 120.0, 1.55, 0.90, 25.0,
      List("花岗岩", "花岗石", "granite")),
    LithologyParams("hard_rock", "坚硬岩", 0.55, 100.0, 1.50, 0.90, 25.0,
      List("坚硬岩石", "硬岩", "hard", "hardrock")),
    LithologyParams("basalt", "玄武岩", 0.52, 110.0, 1.52, 0.90, 25.0,
      List("玄武岩", "basalt")),
    LithologyParams("limestone", "石灰岩（中硬）", 0.42, 180.0, 1.65, 0.80, 25.0,
      List("石灰岩", "灰岩", "石灰石", "limestone")),
    LithologyParams("sandstone", "砂岩", 0.38, 200.0, 1.70, 0.80, 25.0,
      List("砂岩", "sandstone")),
    LithologyParams("conglomerate", "砾岩", 0.45, 160.0, 1.60, 0.85, 25.0,
      List("砾岩", "conglomerate")),
    LithologyParams("dolomite", "白云岩", 0.43, 170.0, 1.62, 0.80, 25.0,
      List("白云岩", "白云石", "dolomite")),
    LithologyParams("shale", "页岩/泥岩（软）", 0.32, 260.0, 1.85, 0.75, 30.0,
      List("页岩", "泥岩", "软岩", "页岩泥岩", "shale", "mudstone")),
    LithologyParams("loess", "黄土/覆盖层", 0.28, 300.0, 1.90, 0.70, 30.0,
      List("黄土", "覆盖层", "土层", "土", "loess", "soil")),
    medium
  )

  /** key -> 参数；请求中同名 key 的参数会覆盖默认值。 */
  val lithologyMap: Map[String, LithologyParams] =
    lithologyTable.map(p => p.key -> p).toMap

  /** 标准 20 段毫秒雷管：(段别, 名义延期 ms, 延期误差半宽 ms)。 */
  val standardDetonators: List[DetonatorStage] = List(
    DetonatorStage(1, 0.0, 0.0),
    DetonatorStage(2, 25.0, 6.0),
    DetonatorStage(3, 50.0, 7.0),
    DetonatorStage(4, 75.0, 8.0),
    DetonatorStage(5, 100.0, 9.0),
    DetonatorStage(6, 125.0, 10.0),
    DetonatorStage(7, 150.0, 11.0),
    DetonatorStage(8, 175.0, 12.0),
    DetonatorStage(9, 200.0, 13.0),
    DetonatorStage(10, 250.0, 16.0),
    DetonatorStage(11, 300.0, 18.0),
    DetonatorStage(12, 350.0, 20.0),
    DetonatorStage(13, 400.0, 22.0),
    DetonatorStage(14, 450.0, 24.0),
    DetonatorStage(15, 500.0, 26.0),
    DetonatorStage(16, 550.0, 28.0),
    DetonatorStage(17, 600.0, 30.0),
    DetonatorStage(18, 650.0, 32.0),
    DetonatorStage(19, 700.0, 34.0),
    DetonatorStage(20, 750.0, 36.0)
  )

  val defaultSettings: Settings = Settings()

  /**
   * 岩性解析：先按 key 精确匹配（含请求覆盖表），再按中文名/别名匹配，
   * 都失败时回退中硬岩缺省参数并由调用方登记 warning。
   */
  def resolveLithology(name: String, overrides: Map[String, LithologyParams]): (LithologyParams, Boolean) = {
    val merged = lithologyMap ++ overrides
    val trimmed = name.trim
    merged.get(trimmed) match {
      case Some(p) => (p, true)
      case None =>
        val lower = trimmed.toLowerCase
        merged.values.find { p =>
          p.displayName == trimmed ||
            p.aliases.exists(a => a == trimmed || a.toLowerCase == lower) ||
            p.key.toLowerCase == lower
        } match {
          case Some(p) => (p, true)
          case None => (medium, false)
        }
    }
  }
}
