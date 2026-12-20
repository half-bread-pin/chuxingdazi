# 地点流程标准节点验收

在独立测试设备或隔离的 Android 用户空间完成首启，准备测试服务配置，关闭「AI 控制」，并将应用停在主地图。每项用例都要求同时传入 `fixtureData=fictional` 和 `placeEnvironment=isolated`。每轮从独立的虚构数据开始，用普通应用界面准备样本。T05 使用可公开查到的地点作为搜索输入，保存时使用虚构名称和清单。执行后按隔离环境的正常流程还原样本及最近搜索。

| 用例类 | 样本和参数 | 核对结果 |
| --- | --- | --- |
| `T02EditPlaceNodeTest` | `t02Name`、`t02Address` 指向一条按完整地址只能检索到一次的未到访地点。点位已在清单 `t02List` 中，备注是 `t02OldNote`。准备不同的 `t02NewNote`。 | 修改备注并标记已到访，保存后按地址重开，核对新备注、已到访和原清单归属。 |
| `T03ManageListsNodeTest` | 资料中仅有一个清单 `t03NeighborList`。另准备两个尚未使用的名称 `t03NewList`、`t03RenamedList`。 | 创建后位于原清单之前，改名后仍在原位，下移一位后位于原清单之后。 |
| `T04ListMembersNodeTest` | `t04List` 已有一个成员。准备同一测试库中尚未加入该清单的地点，传 `t04Name`、`t04Address`、`t04Category`。地址须只匹配目标，且与设备显示值一致。 | 通过名称、地址和分类选中一个候选。核对成员数加一，确认移出该成员后成员数恢复，重开点位确认实体仍在。 |
| `T05SearchPointNodeTest` | `t05Query` 是公开地点的精确检索词，结果首屏出现一个可按名称和上下文定位的新增目标。传 `t05ResultName`、`t05ResultContext`（结果行内的完整城市、区县、地址及可选类别文字）、`t05ResultRegion`（预览中的区域标签文字）、`t05Address`（预览中的独立地址）、`t05AddContext`（添加表单中的城市、区县及地址文字）、`t05SavedName`（新的虚构点位名）、`t05List`（已存在的虚构清单）。目标及近似点均未入库，地址和新的名称在该库中均未使用。 | 核对搜索结果、预览和添加表单指向同地，新点位及清单关系各有保存反馈，回到库中按地址只找到一条并读回指定归属。 |
| `T06FilterPlacesNodeTest` | 仅有三个虚构点位。目标清单 `t06List` 有一个已到访成员和一个未到访成员（`t06Name`、`t06Address`），第三个未到访且不属于该清单。显示标记，所有分类和地区均可见，未到访筛选和清单筛选关闭，且清单筛选的默认选择为「全部」。 | 启用清单筛选后剩两项，再只看未到访后剩目标一项，打开详情读回名称、地址和到访状态，退出详情后恢复初始筛选。 |
| `T07CategoryColorNodeTest` | `t07Category` 是未使用的虚构分类名。用例选择「游乐园」及 RGB (58, 132, 194)。 | 选色页回填新分类草稿，再保存分类。重开时图标仍选中，颜色为 `#3A84C2`。 |

各地点、分类和清单使用可完整读取的短名称，参数保留实际 UI 使用的分隔符和空格。T05 的结果行及添加表单中的地址行可能带多个字段，按界面完整文案传参。选用近期准备且仍能稳定返回的公开地点，当键盘展开时仍可在首屏读取目标。

下列 Debug 调用用 T02 演示参数传递。其他用例替换类名和参数，使用各自独立的样本。

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest `
  '-Pandroid.testInstrumentationRunnerArguments.class=com.visualzyzy.chuxingdazi.a11y.nodes.T02EditPlaceNodeTest' `
  '-Pandroid.testInstrumentationRunnerArguments.fixtureData=fictional' `
  '-Pandroid.testInstrumentationRunnerArguments.placeEnvironment=isolated' `
  '-Pandroid.testInstrumentationRunnerArguments.t02Name=虚构星桥展馆' `
  '-Pandroid.testInstrumentationRunnerArguments.t02Address=虚构云雀路十一号' `
  '-Pandroid.testInstrumentationRunnerArguments.t02List=虚构星桥清单' `
  '-Pandroid.testInstrumentationRunnerArguments.t02OldNote=虚构旧备注' `
  '-Pandroid.testInstrumentationRunnerArguments.t02NewNote=虚构新备注'
```

独立黑盒工程的构建和安装见同目录 [README.md](README.md)。以相同类名和参数运行已安装的测试 APK，各条参数使用 `-e <参数名> <值>`，目标为 `com.visualzyzy.chuxingdazi.accessibilitytest/androidx.test.runner.AndroidJUnitRunner`。需要传含空格的黑盒参数时，确保远端 Shell 保留引号与分隔符。

运行失败时按输出的步骤定位。保存动作超时后停在当前用例，用普通界面核对实际持久化结果，再还原样本。读屏、开关扫描和触摸路径另行验收。
