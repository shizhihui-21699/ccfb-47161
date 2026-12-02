# 露天矿爆破装药与起爆网路校核服务（Scala 3）

面向露天矿爆破设计组的**装药计算 + 堵塞校核 + 振动安全反算 + 雷管段别分配/起爆网路校核**服务。
输入每个炮孔的孔深、孔距、岩性（以及孔径、排距、坐标、分层等可选参数）和附近村庄/水塘等保护对象的
振动速度限值与距离，输出每孔装药量、堵塞长度、各孔/各分层的雷管段别、每段合计药量、振动预测与利用率，
并给出全部违规项与整改建议。

- 纯 Scala 3 标准库实现，**零第三方依赖**，`sbt compile` 即可构建
- 两种使用方式：JSON 文件命令行（`verify`）与 HTTP 服务（`POST /api/verify`）
- 内置 24 项公式/分配自检（`selftest`）
- 自带三个可直接运行的示例场景与已生成的报告

> 安全提示：库中的岩性单耗、萨道夫斯基 K/α、雷管延期误差均为**经验默认值**，
> 用于设计方案的自动化初校与比选；正式爆破设计必须以现场振动监测回归参数、
> 厂家雷管实测延期和爆破工程师签字为准。

---

## 1. 业务模型与计算公式

### 1.1 单孔装药量（体积法）

$$Q = q \cdot a \cdot W \cdot L$$

- `q`：岩性单位炸药消耗量（kg/m³），按岩性经验表取值，可在 `lithologies` 覆盖
- `a`：孔距（m，输入项 `spacingM`）
- `W`：抵抗线/排距（m，`burdenM` 可选；缺省 `W = a / patternDensityCoeff`，密集系数默认 1.25）
- `L`：孔深（m，`depthM`）

分层装药时按 `chargeFraction` 把整孔药量分到各层。

### 1.2 装药柱长度与堵塞长度

装药横截面积 $A=\pi d^2/4$，炸药密度 $\rho$（默认乳化炸药 1150 kg/m³）：

$$l_c = \frac{Q}{\rho A}, \qquad l_{stem} = L - \sum l_{c,i} - \sum l_{interval,i}$$

顶部堵塞长度即孔口剩余段。经验最小堵塞：

$$l_{stem}^{req} = \max(k_c \cdot W,\; k_d \cdot d)$$

其中 `stemmingCoeff`（硬岩约 0.8–0.9）乘抵抗线，`diamStemmingFactor`（默认 25）乘孔径。
`l_stem < l_req` 判 `STEMMING_INSUFFICIENT`（冲孔/飞石风险，blocker），
并反算满足最小堵塞时的单孔最大药量 `maxChargeForStemmingKg`。
孔深连装药柱+层间堵塞都放不下时判 `HOLE_LENGTH_EXCEEDED`。

### 1.3 振动预测与单段最大药量反推（萨道夫斯基 / GB 6722）

$$v = K\left(\frac{Q^{1/3}}{R}\right)^{\alpha}$$

- `v`：质点振动速度（cm/s），`Q`：**同一等效起爆段**的总药量（kg），`R`：爆源到保护对象距离（m）
- `K、α`：按岩性经验取（默认表见 `Defaults.scala`，如花岗岩 K=120/α=1.55，石灰岩 K=180/α=1.65，
  软岩/黄土 K=260–300/α=1.85–1.90；请求中可按岩性 key 或按保护对象覆盖）

按保护对象限值 `[v]` 反推单段允许药量：

$$Q_{max} = R^3\left(\frac{[v]}{K}\right)^{3/\alpha}$$

服务对**每个等效同段组 × 每个保护对象**取组内各发火事件中最保守（最小）的反推值作为该组上限，
并给出预测振速与利用率 `utilization = Q_group / Q_allow`；`utilization > 1` 判 `VIBRATION_LIMIT_EXCEEDED`。
报告的 `vibrationLimits` 还给出每个保护对象在全爆区口径下的保守 `maxStageChargeKg` 限值表。

距离：保护对象给了 `distanceM` 就全局采用；否则用坐标按孔位逐孔计算
（默认水平距离，`distanceMode="3d"` 时计入装药中心深度）。

### 1.4 雷管段别与“叠成同一段”

标准 20 段毫秒雷管表（名义延期 + 延期误差半宽 `toleranceMs`，均可在 `detonators` 自定义）。
每个段别的实际发火区间为 $[t_{nom}-\Delta t,\; t_{nom}+\Delta t]$。
**区间相交的相邻段别会叠合成一个等效同段组**（区间并集），组内所有孔/分层药量合并后再做振动校核；
合并组在报告中标记 `merged=true` 并产生 `DELAY_WINDOW_MERGED` 提示。

### 1.5 孔内分层延时

同一炮孔的多个分层必须分配到名义时差 ≥ `minDeckDelayMs`（默认 25 ms）的不同段别，
否则判 `DECK_DELAY_TOO_SHORT`；即使名义时差满足，若雷管误差窗口重叠也会给 `DECK_TIMING_OVERLAP` 警告
（且两组会在时序分组中自动合并校核）。

### 1.6 自动段别分配算法

当 `assignment` 为空（或只给了部分孔的人工指定）时，`Engine.assignEvents` 执行确定性贪心分配：

1. 发火事件按起爆顺序排序（`initOrder`，缺省输入顺序；同孔自下而上）；
2. 每个事件从满足“段别名义延时不早于上一事件、且同孔下层延时 + `minDeckDelayMs`”的最早段别开始试；
3. 每次试放都重建延时叠合分组并跑全部振动校核（含可选 `maxStageChargeKg` 全局单段硬上限），
   选第一个**全部可行**的段别；
4. 若没有可行段别，选最紧利用率最小的段别做最佳努力放置，登记 `NO_FEASIBLE_STAGE`，
   最终报告仍输出完整超限明细与整改建议；
5. 人工 `assignment` 可全量（既有网路校核模式）或部分锁定（其余自动补配）；
   引用不存在的孔/层、重复指定、段别不在表中等均报 blocker。

---

## 2. 目录结构

```
.
├── build.sbt                         # sbt 构建（Scala 3.3.4，无第三方依赖）
├── project/build.properties          # sbt 2.1.0
├── src/main/scala/com/mine/blast/
│   ├── json/Json.scala               # 零依赖 JSON 解析器/写入器/取值辅助
│   ├── Domain.scala                  # 输入/中间量/报告全部 case class
│   ├── Defaults.scala                # 岩性经验参数表 + 标准 20 段雷管表 + 岩性别名解析
│   ├── Engine.scala                  # 装药/堵塞/振动/时序分组/贪心分配（纯函数）
│   ├── Protocol.scala               # JSON 请求解码与报告编码
│   ├── Service.scala                 # 语义校验 + 编排 + 问题汇总 + 整改建议
│   ├── Cli.scala                     # 命令行入口（verify/serve/selftest/help）
│   ├── Server.scala                   # JDK HttpServer 实现的 HTTP 服务
│   └── SelfTest.scala                # 24 项内置自检
├── examples/
│   ├── project.json                  # 主示例：15 孔/混合岩性/1 个分层孔/村庄+水塘
│   ├── project.report.json           # 主示例的校核报告（PASS，自动分配 8 段）
│   ├── violation.json                # 失败草案：全同段 + 浅孔堵塞不足 + 分层同段
│   ├── violation.report.json         # 对应报告（FAIL，4 个 blocker）
│   ├── overlap.json                   # 延时误差窗口叠合识别示例
│   └── overlap.report.json           # 对应报告（PASS + 1 条叠合 info）
└── scripts/
    ├── selftest.sh                   # 运行自检
    ├── demo.sh                       # 跑主示例并刷新 project.report.json
    └── serve.sh [port]              # 启动 HTTP 服务（默认 8080）
```

---

## 3. 环境与构建

- JDK 17 或 21（本机验证：Homebrew OpenJDK 21.0.13 + sbt 2.1.0 + Scala 3.3.4）
- sbt 1.x / 2.x 均可（`project/build.properties` 固定 2.1.0；首次构建会下载 Scala 编译器，需网络或本机缓存）

```bash
# 编译
sbt compile

# 内置自检（24 项，退出码 0/1）
sbt runMain com.mine.blast.Cli selftest
# 或
./scripts/selftest.sh
```

> 本机若 `java` 指向 macOS 占位程序（“Unable to locate a Java Runtime”），
> 请设置 `JAVA_HOME`，例如：
> `export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`
> （`scripts/*.sh` 会自动探测 Homebrew 的 JDK 17/21）。

---

## 4. 命令行用法

```bash
# 校核 examples/project.json，报告写到 examples/project.report.json
sbt "runMain com.mine.blast.Cli verify examples/project.json examples/project.report.json"

# 报告输出到 stdout（不传输出路径）
sbt "runMain com.mine.blast.Cli verify examples/project.json"

# 从标准输入读 JSON
cat request.json | sbt "runMain com.mine.blast.Cli verify -"

# 失败草案：status=FAIL，CLI 退出码 1（便于接入 CI / 设计校验流水线）
sbt "runMain com.mine.blast.Cli verify examples/violation.json out.json"
```

退出码：`0` = PASS（无 blocker）；`1` = 校核发现 blocker（报告已写出）；`2` = 输入解析/语义错误。

> 管道用法提示：`sbt runMain` 会把 sbt 自己的 `[info]`/`[success]` 日志混进 stdout，
> 直接 `| jq` 会解析失败。需要纯 JSON 输出时用 `scripts/cli.sh`（它先 `sbt compile`
> 再用 `java -cp` 直接运行，stdout 只有报告）：
>
> ```bash
> cat examples/project.json | ./scripts/cli.sh verify - | jq '.status'
> ./scripts/cli.sh verify examples/violation.json /tmp/out.json   # FAIL 时退出码 1
> ```

---

## 5. HTTP 服务

```bash
./scripts/serve.sh 8080
# 或 sbt "runMain com.mine.blast.Server 8080"
```

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/health` | 健康检查 |
| GET | `/` | 中文服务说明页 |
| POST | `/api/verify` | body 为输入 JSON，返回报告 JSON；请求本身非法返回 400 |

```bash
curl -s -X POST http://127.0.0.1:8080/api/verify \
  -H 'Content-Type: application/json; charset=utf-8' \
  --data-binary @examples/project.json | jq '.status, .summary'
```

注意：校核发现违规时 HTTP 状态仍是 `200`（服务成功处理了请求），
设计是否通过看报告里的 `status`（`PASS`/`FAIL`）与 `issues[].severity`；
只有请求 JSON 非法或字段缺失才返回 `400`。

---

## 6. 输入 JSON 字段

顶层：

| 字段 | 必填 | 说明 |
|---|---|---|
| `project` | 否 | 工程名称，默认“未命名爆破工程” |
| `settings` | 否 | 全局参数，见下 |
| `lithologies` | 否 | 岩性参数覆盖/扩展，key 与孔的 `lithology` 对应；未给字段从经验表同名 key 继承 |
| `detonators` | 否 | 雷管段别表 `[{stage, nominalDelayMs, toleranceMs}]`；缺省用标准 20 段 |
| `holes` | **是** | 炮孔数组，至少 1 个 |
| `receptors` | 否 | 保护对象数组（村庄/水塘等）；为空则只做装药/堵塞/网路时序校核 |
| `assignment` | 否 | 人工段别分配；空数组 = 全自动分配 |

`settings`：

| 字段 | 默认 | 含义 |
|---|---|---|
| `holeDiameterMm` | 140 | 全局孔径 mm（孔级 `diameterMm` 可覆盖） |
| `explosiveDensityKgM3` | 1150 | 炸药密度 |
| `patternDensityCoeff` | 1.25 | 密集系数 m=a/W，未给 `burdenM` 时 W=a/m |
| `defaultDeckIntervalM` | 2.0 | 分层间默认间隔堵塞 m |
| `minIntervalStemmingM` | 1.5 | 分层间隔堵塞最小值（不足 warning） |
| `minDeckDelayMs` | 25 | 同孔分层最小名义延时差 |
| `distanceMode` | `horizontal` | `horizontal` / `3d` |
| `chargeSafetyFactor` | 1.0 | 反推药量再除以该系数（工程裕度） |
| `maxStageChargeKg` | 无 | 全局单段药量硬上限（可选） |

`holes[]`：`id`(必填)、`depthM`(必填,>0)、`spacingM`(必填,>0)、`lithology`(必填，key 或中文名如“花岗岩”)、
`x/y`（孔口坐标，默认 0）、`diameterMm`、`burdenM`（排距/抵抗线）、`initOrder`（起爆顺序）、
`decks[]`（分层：`id`、`chargeFraction`、`label`、`intervalStemmingM`；列表自下而上，比例和自动归一）。

`receptors[]`：`id`(必填)、`name`、`kind`（`village`/`pond`/`structure`/`other`）、
`allowableVCmS`(必填, cm/s)、`x/y` 与 `distanceM`（**二选一或都给**：有坐标按孔算距离，
给 `distanceM` 则全爆区采用该距离）、`k/alpha`（按传播路径覆盖衰减系数）。

`assignment[]`：`{holeId, deckId?, stage}`；单分层孔可省略 `deckId`，分层孔必须指定层 id
（默认 `<holeId>-D1`、`<holeId>-D2`…，或用 `decks[].id`）。

### 报告要点

- `status`：`PASS`（无 blocker）/ `FAIL`
- `summary`：孔数、发火单元数、保护对象数、使用段别数、等效组数、叠合组数、总药量、最大段药量、各级问题计数
- `vibrationLimits[]`：每个保护对象的反推保守单段上限
- `holes[]`：每孔体积、设计药量、装药柱长、实际/要求堵塞长度、是否合格、分层明细、孔级问题
- `network.stages[]`：每段名义延时/误差窗口/是否使用/段合计药量/孔与层明细
- `network.groups[]`：等效同段组（含合并段别、时间窗口、总药量）
- `network.deckDelays[]`：分层延时校核
- `vibrationChecks[]`：组×保护对象的距离、K/α、允许药量、预测振速、限值、利用率、是否合格
- `issues[]`：`code/severity/target/message/details`，严重级 `blocker > warning > info`
- `recommendations[]`：可执行的中文整改建议

问题代码：`STEMMING_INSUFFICIENT`、`HOLE_LENGTH_EXCEEDED`、`DECK_INTERVAL_SHORT`、
`LITHOLOGY_DEFAULTED`、`DECK_FRACTION_NORMALIZED`、`VIBRATION_LIMIT_EXCEEDED`、
`DECK_DELAY_TOO_SHORT`、`DECK_TIMING_OVERLAP`、`DELAY_WINDOW_MERGED`、
`NO_FEASIBLE_STAGE`、`STAGE_CHARGE_LIMIT`、`UNKNOWN_DETONATOR_STAGE`、
`ASSIGNMENT_TARGET_INVALID`、`ASSIGNMENT_DUPLICATE`、`ASSIGNMENT_DECK_REQUIRED`、
`ASSIGNMENT_PARTIAL_AUTO` 及输入校验类。

---

## 7. 示例场景结果（本机实跑）

- `examples/project.json` → **PASS**：15 孔 16 个发火单元，自动分配 8 个段别；
  东水塘（限值 1.2 cm/s，最近约束点 R≈123 m，石灰岩 K=180/α=1.65）反推单段上限约 207 kg，
  算法把第 4 段压到利用率 97.2%（286.5 kg 对 294.7 kg 上限），下一孔因并入会超限 2% 而自动改派第 8 段；
  分层孔 H11 上下层自动落到 5/6 段（名义时差 25 ms，窗口不叠合）。
- `examples/violation.json` → **FAIL，4 个 blocker**：8 个发火单元全部压在第 1 段（642.5 kg），
  山前村预测 4.95 cm/s（限值 1.5，利用率 877%）、旧水塘 5.50 cm/s（限值 1.0，利用率 2714%）；
  浅孔 SH1 堵塞仅 1.56 m < 3.74 m；分层孔 D1 上下层同段（延时差 0）。
- `examples/overlap.json` → **PASS + 1 info**：第 2/3 段名义差 25 ms 但误差半宽各 20 ms，
  发火窗口 [5,45] 与 [30,70] 相交，合并为 G2（[5,70] ms，45.6 kg）一并校核。

---

## 8. 后续可扩展方向

1. 接入现场监测回归的 K/α 与雷管实测延期分布，替换经验表/固定公差（可加概率叠合模型）；
2. 坐标接入 GIS/CAD（DXF/GeoJSON）与爆区地形高程，距离改三维射线/地形折减；
3. 分配算法升级为带顺序约束的约束规划/搜索（当前为确定性贪心，已保证输出可解释、可复现）；
4. 增加装药结构（耦合/不耦合、空气间隔）对装药柱长度与单耗的修正；
5. 服务化持久化：工程/方案版本、报告归档、审批流；可加 `circe`/`pekko-http` 但当前零依赖设计更利于离线交付。
