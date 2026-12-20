# 我的出行搭子 (chuxingdazi)

一个**本地优先**的 Android 出行规划应用。用私人地点簿收藏想去的地方，再把它们排进多日行程，按当天的安排规划路线并导航。

## 一、应用功能

- **私人地点簿**：通过搜索或地图选点收藏地点，用内置或自定义分类及清单整理，按分类、地区或清单筛选。
- **多日行程**：在时间轴上安排点位，支持跨天和拖拽调整。可查看行程地图、按某天的安排规划路线，并创建行程物资清单。
- **路线与导航**：支持驾车、步行、骑行和公交路线，可添加途经点、比较方案和预览分段详情。四种方式均可在应用内导航，也可跳转到百度、高德或腾讯地图。
- **本地数据与备份**：点位和行程等数据保存在设备上，可导出 JSON 备份并增量导入。地图、检索、算路和导航等联网功能使用腾讯位置服务。
- **AI 控制**：支持兼容的 AI 应用通过 Android AppFunctions 调用点位、行程和导航等功能。可在「设置 → AI 控制」中打开「启用 AI 控制」开关，默认关闭。
- **无障碍控制**：支持Accessibility 无障碍服务。

## 二、从 APK 使用

1. 下载与设备匹配的 APK（`arm64-v8a`、`armeabi-v7a` 或 `universal`）。[Releases](https://github.com/half-bread-pin/chuxingdazi/releases)
2. 在 Android 7.0（API 24）及以上安装。AppFunctions 需要 Android 16（API 36）及以上。定位和导航请使用 ARM 真机。
3. 同签名的新版本可覆盖安装并保留本地数据。
4. **要正常使用应用所有功能，还需在首次启动引导或「设置 → 地图密钥（Key）」填入自己的 Key，启用地图、搜索、算路和导航。**创建和配置Key的方式：
  * 在[腾讯位置服务控制台 → 应用管理 → 我的应用](https://lbs.qq.com/dev/console/application/mine)中`创建应用`，然后点击`+添加Key`
    * 启用 `WebServiceAPI` 和 `SDK-导航SDK`，在SDK下方的文本栏中填入 Android 包名 `com.visualzyzy.chuxingdazi`。
  * 进入[腾讯位置服务控制台 → 配额管理 → 账户配额](https://lbs.qq.com/dev/console/quota/account)，点击`一键分配/回收`，选中刚才创建的Key，再点击`一键分配`。
  * 已填写的Key，可以在「设置 → 地图密钥（Key）」中修改。Key不随应用分发，不进入备份文件。

## 三、从源码使用

应用使用 Kotlin、Jetpack Compose（Material 3）、Room、DataStore 和 Hilt。地图与定位使用腾讯导航 SDK 内置能力，公交导航由应用结合腾讯公交数据、步行引导和乘车提示实现。

**构建步骤**

1. 安装 JDK 17 和 Android SDK Platform 37。项目使用 Gradle Wrapper 9.3.1 和 AGP 9.1.1，首次同步需联网下载依赖。
2. 用支持 AGP 9.1.1 的 Android Studio 打开项目并运行 `app`，或在项目根目录执行 `.\gradlew.bat :app:assembleDebug`（Windows）或 `./gradlew :app:assembleDebug`（macOS / Linux）。
3. 安装后按上面的步骤配置腾讯位置服务 Key。

**打包与签名**

Debug 构建使用默认调试签名。签名发布包时，自备 keystore，在 `keystore/keystore.properties` 填写 `storeFile`、`storePassword`、`keyAlias` 和 `keyPassword`，再构建 `:app:assembleRelease`。

## 四、关于 AI 开发

本应用由 **AI 编程助手**开发完成。人负责提出需求、验收功能与把控方向，AI 负责产品方案设计、代码编写与测试。项目中如遇问题，欢迎提出 Issue 或建议。
