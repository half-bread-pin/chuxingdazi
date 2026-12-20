# 行程与物资标准节点验收

在独立测试设备或隔离的 Android 用户空间完成首启，关闭「AI 控制」，将应用停在主地图。每项用例同时要求 `fixtureData=fictional` 和 `tripEnvironment=isolated`。每轮使用独立的虚构资料，通过普通应用界面准备样本。为写入用例准备初始状态，通过后按隔离环境的正常流程还原样本。所有名称及 T09 地址以「虚构」开头并使用能完整显示的短文案，日期格式为 `yyyy-MM-dd`。每轮只保留本用例使用的行程，使目标能在列表首屏唯一识别。

| 用例类 | 样本和参数 | 核对结果 |
| --- | --- | --- |
| `T08CreateTripNodeTest` | 行程列表为空。传新的行程名 `t08Trip`，开始日期 `t08Start` 和结束日期 `t08End`。开始日期在设备当前月或相邻月，结束日期不早于开始日期，且在开始月或次月。 | 选择并核对两个日期后创建，返回行程列表按名称、日期和计数重新找到并打开。 |
| `T09FirstArrangementNodeTest` | 空的两天行程 `t09Trip`，传 `t09Start`、`t09End`。虚构点位 `t09Place` 尚未加入行程，`t09Address` 是该点位在选择器中显示的完整地址且在库内唯一，名称在筛选后的候选中唯一。 | 从点位库勾选目标，确认加入待安排池，在第二天保存 `09:15` 至 `10:20`。重开该段核对行程、点位、日期及起止时间。 |
| `T10MultipleArrangementsNodeTest` | 一天行程 `t10Trip`，日期 `t10Date`。仅有一个点位 `t10Place` 和该点位的一段安排 `09:15` 至 `10:20`。 | 添加同日第二段 `13:25` 至 `14:35`，按原时段切换到第二段并将结束改为 `15:45`。核对总段数为二，重读两段时间。 |
| `T11PackingProgressNodeTest` | 一天行程 `t11Trip`，日期 `t11Date`，点位和物资列表均为空。传待新增物资名 `t11Item`。 | 添加并勾选目标物资，核对清单页已确认数与总数，返回时间轴核对入口进度 `1/1`。 |
| `T12TripMapNodeTest` | 两天行程 `t12Trip`，传 `t12Start`、`t12End`。四个不同的虚构点位，第一天有一个同日段，第二天 `t12FirstPlace` 的同日段从 `09:15` 开始，`t12SecondPlace` 的同日段从 `13:25` 开始，第四个点位待安排。 | 从时间轴打开行程地图，核对全部节点数后切换第二天，读顺序、日期和待安排数，从顺序列表打开第二天的首个点位并读回详情。 |

下列 Debug 命令以 T11 为例。其他用例使用自己的类名和样本参数。

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest `
  '-Pandroid.testInstrumentationRunnerArguments.class=com.visualzyzy.chuxingdazi.a11y.nodes.T11PackingProgressNodeTest' `
  '-Pandroid.testInstrumentationRunnerArguments.fixtureData=fictional' `
  '-Pandroid.testInstrumentationRunnerArguments.tripEnvironment=isolated' `
  '-Pandroid.testInstrumentationRunnerArguments.t11Trip=虚构星桥行程' `
  '-Pandroid.testInstrumentationRunnerArguments.t11Date=2026-12-20' `
  '-Pandroid.testInstrumentationRunnerArguments.t11Item=虚构折叠水壶'
```

候选发布包的独立测试 APK 构建和安装见 [README.md](README.md)。使用相同类名和参数运行已安装的测试 APK，各项参数使用 `-e <参数名> <值>`，目标为 `com.visualzyzy.chuxingdazi.accessibilitytest/androidx.test.runner.AndroidJUnitRunner`。

发生写入超时时保留当前页面，通过普通应用界面核对持久化结果后再恢复虚构样本。读屏与开关扫描分别人工复测。
