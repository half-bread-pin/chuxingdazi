# Android 无障碍测试

## Compose 组件

在隔离的测试设备上运行首启、搜索、筛选和内存数据库页面用例。页面用例只在独立 Activity 中准备虚构资料，通过系统节点进行编辑和核对。首启用例调用内存回调，不写入真实协议决定。

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.package=com.visualzyzy.chuxingdazi.a11y.compose'
```

## 系统标准节点

在测试设备上安装候选发布包，完成首启并进入可见「设置」入口的主地图。先处理任何系统权限或首启弹窗。构建独立测试 APK 时，将 `ANDROID_HOME` 指向用于应用构建的 Android SDK。

```powershell
.\gradlew.bat -p app/src/androidTest/blackbox assembleDebug
adb -s <serial> install -t -r app/src/androidTest/blackbox/build/outputs/apk/debug/chuxingdazi-a11y-blackbox-debug.apk
```

测试包 `com.visualzyzy.chuxingdazi.accessibilitytest` 以自己的包为 instrumentation 目标。它使用系统启动入口和 `UiAutomation` 验证已安装的候选包，可以与任意签名的候选包并存。以下示例中的 `<serial>` 替换为测试设备序列号。

### 首启四个独立动作

在没有作出隐私选择的全新隔离环境中，确认两份协议入口、同意与退出分别具备标准点击动作。该用例只读取和滚动，不执行决定。首次安装后应先做这一项，再由测试人员准备业务前置条件。

```powershell
adb -s <serial> shell am instrument -w `
  -e class com.visualzyzy.chuxingdazi.a11y.nodes.FirstRunControlsNodeTest `
  -e firstRun unanswered `
  com.visualzyzy.chuxingdazi.accessibilitytest/androidx.test.runner.AndroidJUnitRunner
```

### 只读冒烟

此用例接受空库。它验证无匹配检索、清空检索和返回，并在 `AccessibilitySmoke` 日志中记录 AI 控制开关的布尔值。开关的原状态可为开或关。

```powershell
adb -s <serial> shell am instrument -w `
  -e class com.visualzyzy.chuxingdazi.a11y.nodes.ReadOnlyNodeSmokeTest `
  com.visualzyzy.chuxingdazi.accessibilitytest/androidx.test.runner.AndroidJUnitRunner
```

### 红米上的 16 条独立样本

以下命令使用 PowerShell 7。先退出其他正在测试的会话，用 `adb -s <serial> shell dumpsys activity instrumentation` 核对。AppFunctions 测试代理的 `ShellIdentityInstrumentation` 会一直占用 UiAutomation。确认该代理的测试已结束时，可以单独执行 `adb -s <serial> shell am force-stop --user 0 com.example.appfunctions.agent`。不要停止正在使用的其他会话。

样本工程使用应用原包名与签名，须先留存可恢复的同签名发布 APK 并核对哈希。首启选择和地图配置沿用应用自己的读取流程，业务库及测试中的界面偏好存放在内存里，AI 控制关闭。每条路径前重新启动进程，重建六个点位、一份清单和五个行程。T05 按[上海图书馆公布的地址](https://www.library.sh.cn/guide/address)核对东馆的检索结果和入口门牌号，T13–T16 使用固定坐标，需腾讯服务可用。T08 使用手机当月的 18 到 19 日。T15 样本需要至少两个驾车方案，只有一个方案时需另换两条以上路线可用的样本再验。

```powershell
$serial = '<serial>'
$release = 'dist/chuxingdazi-1.2.0-a11y-focus-arm64-v8a.apk'
$sample = 'build/a11y-device/app/build/outputs/apk/release/app-release.apk'
$blackbox = 'app/src/androidTest/blackbox/build/outputs/apk/debug/chuxingdazi-a11y-blackbox-debug.apk'
./app/src/androidTest/fixtures/Prepare-IsolatedApp.ps1
.\gradlew.bat -p build/a11y-device :app:assembleRelease -PtargetAbi=arm64-v8a
.\gradlew.bat -p app/src/androidTest/blackbox assembleDebug
Get-FileHash $release, $sample, $blackbox
```

核对构建成功、APK 签名与设备，保持屏幕解锁并关闭辅助服务。仅将临时样本包装在本次测试设备上，不要分发。脚本核对设备上两个 APK 的哈希，测试端另查应用标签。只记录通过、失败和断点。单独复测可传 `-Cases 1,8,14`。

```powershell
adb -s $serial install -t -r $blackbox
try {
    adb -s $serial install -r $sample
    if ($LASTEXITCODE -ne 0) { throw '样本安装失败' }
    ./app/src/androidTest/fixtures/Invoke-SampleSuite.ps1 -Serial $serial
} finally {
    adb -s $serial install -r $release
    if ($LASTEXITCODE -ne 0) { throw '正式包恢复失败，请保留应用数据并重试覆盖安装' }
}
```

核对 `pm path` 指向的 `base.apk` 与本地正式包的 SHA-256 一致，再跑上面的只读冒烟。测试机原先没有独立黑盒时，完成测试后可卸载 `com.visualzyzy.chuxingdazi.accessibilitytest`。不要清除主应用数据或卸载主应用。

需要同时验证 T12 点位行在详情展开及关闭时保留系统无障碍焦点，可在隔离样本安装期间传入 `-Cases 12 -VerifyMapFocus`。独立黑盒的对应参数是 `-e verifyMapFocus true`，需要 `sampleSet=T12`。确认 TalkBack 等实际辅助服务已关闭。测试临时通过 `UiAutomation` 请求触摸探索，结束时恢复连接配置。

### 读屏和开关扫描

结束标准节点测试，再分别使用实际服务验证焦点、朗读、扫描、激活、滚动和返回。关闭服务后单独复核触摸。不要将普通 `uiautomator dump` 或默认 UiAutomation 与服务复测混用。

Android 14 起可在独立诊断环节通过 `AssistiveServiceProbeTest` 记录目标包的焦点变化。用 `-e class com.visualzyzy.chuxingdazi.a11y.nodes.AssistiveServiceProbeTest -e serviceProbe talkback -e observeMs 60000` 启动独立黑盒，开关控制时改为 `switch-access`。该用例保留已启用的辅助服务，过滤输出并且不发出操作。参数只标记场景，不能证明服务已绑定、语音正确或业务完成。实际服务和业务结果需分别核实。

### T01 同名异址

通过普通应用流程准备两条同名异址的虚构点位。将目标点位加入一个虚构清单，并记录其类别与到访状态。确认名称检索恰好匹配这两条记录，且目标完整地址只匹配目标点位。以下各值是示例，执行时填入本轮创建的虚构样本。用例从主地图开始，查询并打开目标点位，核对详情，再返回管理页按地址检索。

```powershell
adb -s <serial> shell am instrument -w `
  -e class com.visualzyzy.chuxingdazi.a11y.nodes.T01LocalPlaceNodeTest `
  -e fixtureData fictional `
  -e t01Name 虚构星桥展馆 `
  -e t01TargetAddress 虚构云雀路十一号 `
  -e t01OtherAddress 虚构绒云路二十一号 `
  -e t01Category 其他 `
  -e t01List 虚构星桥清单 `
  -e t01Visited false `
  com.visualzyzy.chuxingdazi.accessibilitytest/androidx.test.runner.AndroidJUnitRunner
```

Debug 系统节点测试使用相同的类和参数。用 `:app:connectedDebugAndroidTest` 将类名和样本值作为 `-Pandroid.testInstrumentationRunnerArguments.<key>=<value>` 传入，或将上文命令的末项替换为 `com.visualzyzy.chuxingdazi.test/androidx.test.runner.AndroidJUnitRunner` 并安装对应的 Debug 应用和测试包。

在 `a11y.nodes` 包的同一目录扩展用例并继承 `StandardNodeTest`。依赖样本的用例先调用 `requireFictionalFixtures()`。每次动作后通过 `awaitVisible`、`awaitRow` 或适合该步骤的观察确认结果。联网结果可通过 `awaitVisible(..., timeoutMs = 30_000)` 调整观察时限。步骤名称使用固定措辞，样本值仅进入选择器与表单输入。

### 其余闭环

- [T02–T07 地点、清单与分类](PlaceFlows.md)
- [T08–T12 行程、时间和物资](TripFlows.md)
- [T13–T16 路线、预览和取消导航](RouteFlows.md)

仅在为相应用例准备的隔离环境中传入虚构样本参数。用例遇到身份不唯一、缺少可用动作或结果无法确认时应停止。设备上的真实资料不得充当写入、删除或移动样本。请单独进行读屏、开关扫描和触摸复测。
