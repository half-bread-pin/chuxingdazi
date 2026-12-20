# 路线流程标准节点验收

在独立测试设备或隔离的 Android 用户空间准备样本，完成首启和网络配置，关闭「AI 控制」与应用定位权限，将应用停在主地图。各用例均要求 `fixtureData=fictional` 与 `routeEnvironment=isolated`。使用虚构名称和地址的库内点位，并用普通界面将它们标到可稳定算出驾车路线的公开道路附近。各站坐标互异。首次进入路线页时先由测试人员阅读「（重要）开始规划前注意事项」，在隔离环境用其「不再提示」选项完成准备。

| 用例类 | 样本参数 | 读回结果 |
| --- | --- | --- |
| `T13RoutePlanningNodeTest` | `t13Start`、`t13StartContext`、`t13End`、`t13EndContext`。 | 固定起终点回填到对应行。选择驾车并确认后读到选中方案和时长。 |
| `T14RouteWaypointsNodeTest` | `t14Start`、`t14StartContext`、`t14End`、`t14EndContext`。另准备两个不同途经点，传 `t14First`、`t14FirstContext`、`t14Second`、`t14SecondContext`。 | 确认本轮新增两站。完成初始规划后，用第二站的上移动作交换站序，核对顺序和序号，重新规划并读回。 |
| `T15RoutePreviewNodeTest` | `t15Start`、`t15StartContext`、`t15End`、`t15EndContext`。`t15SegmentInstruction` 为首个驾车方案中一条可唯一定位的分段行驶指示，按预览展开后的完整文案传入。 | 展开预览，核对该段指示、距离和时长。出现两个及以上方案时，在预览中切换，返回后验证规划页保留原选择。 |
| `T16TripDayNavigationNodeTest` | `t16Trip`、`t16TripRange` 为行程列表中的标题和完整日期区间。准备同周的短行程，使目标日期胶囊首屏可见。`t16Date` 为 `yyyy-MM-dd`，`t16Weekday` 为日期胶囊中的 `周几`。目标日有两个不同地点的当天安排，按时间先后传 `t16Start`、`t16StartTime`、`t16End`、`t16EndTime`，时间为 `HH:mm`。 | 核对出发面板的日期、两站和时间，从第一个点出发，等待驾车路线自动规划。打开「怎么走？」读取选项，取消并核对仍停在这条已规划路线。 |

T13–T15 的起终点名称及副标题使用点位选择面板中显示的完整文字，副标题通常为地址与分类。T14 两个途经点的 `Context` 使用「选择途径点」行内的分类与地区文字。使用简短且两两不同的样本名，并让需选择的点位在各自点位列表首屏可见。T16 将出发日设为不同于初始时间轴视口的一天，以检查日期切换。用可重复返回分段详情的短线路作为 T15 样本。

Debug 构建通过 `:app:connectedDebugAndroidTest` 传入用例的完整类名及其参数。下面以 T13 为例，参数替换成当前隔离环境里实际显示的虚构样本值。

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest `
  '-Pandroid.testInstrumentationRunnerArguments.class=com.visualzyzy.chuxingdazi.a11y.nodes.T13RoutePlanningNodeTest' `
  '-Pandroid.testInstrumentationRunnerArguments.fixtureData=fictional' `
  '-Pandroid.testInstrumentationRunnerArguments.routeEnvironment=isolated' `
  '-Pandroid.testInstrumentationRunnerArguments.t13Start=虚构星桥起点' `
  '-Pandroid.testInstrumentationRunnerArguments.t13StartContext=虚构云雀路十一号' `
  '-Pandroid.testInstrumentationRunnerArguments.t13End=虚构星桥终点' `
  '-Pandroid.testInstrumentationRunnerArguments.t13EndContext=虚构绒云路二十一号'
```

独立测试 APK 的构建和安装见 [Android 无障碍测试](README.md)。黑盒运行使用相同的完整类名和 `-e <参数名> <值>`，instrumentation 目标为 `com.visualzyzy.chuxingdazi.accessibilitytest/androidx.test.runner.AndroidJUnitRunner`。传含空格的副标题或日期区间时，保留远端 Shell 参数中的空格和分隔符。步骤失败时按输出的固定中文步骤定位。样本值与路线内容仅用于界面操作和核对。
