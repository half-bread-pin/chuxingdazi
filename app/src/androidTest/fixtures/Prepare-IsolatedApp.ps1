#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath "$PSScriptRoot/../../../..").Path
$stage = Join-Path $repo 'build/a11y-device'
if (-not (Test-Path -LiteralPath "$PSScriptRoot/A11ySamples.kt")) { throw '缺少虚构数据' }
if (-not (Test-Path -LiteralPath "$repo/keystore/keystore.properties")) { throw '请先准备项目的本地发布签名' }

function Write-IsolatedSource([string]$path, [string]$text) {
    $file = [IO.Path]::GetFullPath((Join-Path $stage $path))
    if (-not $file.StartsWith("$stage\", [StringComparison]::OrdinalIgnoreCase)) { throw '输出范围错误' }
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($file)) | Out-Null
    if (-not [IO.File]::Exists($file) -or [IO.File]::ReadAllText($file) -cne $text) {
        [IO.File]::WriteAllText($file, $text, [Text.UTF8Encoding]::new($false))
    }
}
function Read-ProjectSource([string]$path) {
    [IO.File]::ReadAllText((Join-Path $repo $path)).Replace("`r`n","`n")
}

# 测试工程位于构建目录，不修改主工程和正式发布源集。
foreach ($path in @('settings.gradle.kts','build.gradle.kts','gradle/libs.versions.toml','app/proguard-rules.pro')) {
    Write-IsolatedSource $path (Read-ProjectSource $path)
}
$properties = Get-Content -LiteralPath "$repo/gradle.properties" | Where-Object {
    $_ -match '^(android\.|kotlin\.code\.style=|org\.gradle\.(jvmargs|configuration-cache)=)'
}
Write-IsolatedSource 'gradle.properties' ($properties -join "`n")
$gradle = (Read-ProjectSource 'app/build.gradle.kts').Replace('rootProject.file("keystore/', 'rootProject.file("../../keystore/')
$gradle += @'

android.sourceSets.named("main") {
    res.setSrcDirs(listOf(rootProject.file("../../app/src/main/res")))
    assets.setSrcDirs(listOf(rootProject.file("../../app/src/main/assets")))
    jniLibs.setSrcDirs(listOf(rootProject.file("../../app/src/main/jniLibs")))
}
'@
Write-IsolatedSource 'app/build.gradle.kts' $gradle
$manifest = (Read-ProjectSource 'app/src/main/AndroidManifest.xml').Replace('android:label="@string/app_name"', 'android:label="出行搭子·虚构数据"')
if (!$manifest.Contains('android:label="出行搭子·虚构数据"')) { throw '测试包须有可区分的应用名' }
Write-IsolatedSource 'app/src/main/AndroidManifest.xml' $manifest
$pkg = 'app/src/main/java/com/visualzyzy/chuxingdazi'
$database = "$pkg/di/DatabaseModule.kt"
$prefs = "$pkg/data/prefs/Prefs.kt"
$source = (Read-ProjectSource $database).Replace('Room.databaseBuilder(context, ChuxingdaziDatabase::class.java, ChuxingdaziDatabase.NAME)', 'Room.inMemoryDatabaseBuilder(context, ChuxingdaziDatabase::class.java)')
$source = $source.Replace('            .build()', '            .build().also { db -> kotlinx.coroutines.runBlocking { com.visualzyzy.chuxingdazi.qa.seedSamples(db) } }')
if ($source.Contains('Room.databaseBuilder(') -or !$source.Contains('Room.inMemoryDatabaseBuilder(') -or !$source.Contains('seedSamples(db)')) { throw '未能隔离应用数据库' }
Write-IsolatedSource $database $source
Write-IsolatedSource "$pkg/qa/A11ySamples.kt" ([IO.File]::ReadAllText("$PSScriptRoot/A11ySamples.kt"))

# 保留应用原有的协议和地图配置读取路径。其他状态只存在于进程内。
$source = Read-ProjectSource $prefs
$stored = 'internal val Context.dataStore by preferencesDataStore(name = "settings")'
$stub = @'
private val Context.installedSettings by preferencesDataStore(name = "settings")
private object SessionPreferences : DataStore<Preferences> {
    // 隔离样本冷启动时不重复下载全国行政区划。
    private val state = kotlinx.coroutines.flow.MutableStateFlow(
        androidx.datastore.preferences.core.preferencesOf(
            longPreferencesKey("district_last_updated") to System.currentTimeMillis(),
        ),
    )
    private val mutex = kotlinx.coroutines.sync.Mutex()
    override val data: Flow<Preferences> = state
    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        mutex.withLock { transform(state.value).also { state.value = it } }
}
internal val Context.dataStore: DataStore<Preferences> get() = SessionPreferences
'@
if (!$source.Contains('longPreferencesKey("district_last_updated")')) { throw '无法确认行政区划更新间隔' }
$source = $source.Replace($stored, $stub)
$source = $source.Replace('context.dataStore.data.map { it[KEY_PRIVACY_AGREED]', 'context.installedSettings.data.map { it[KEY_PRIVACY_AGREED]')
$source = $source.Replace('context.dataStore.data.map { it[KEY_SDK_KEY]', 'context.installedSettings.data.map { it[KEY_SDK_KEY]')
$source = $source.Replace("val p = context.dataStore.data.first()`n        return Snapshot(", "val p = context.installedSettings.data.first()`n        return Snapshot(")
$source = $source.Replace('aiControlStore(appContext).data.map','SessionPreferences.data.map').Replace('aiControlStore(appContext).edit', 'SessionPreferences.edit')
if (!$source.Contains('get() = SessionPreferences') -or $source.Contains('installedSettings.edit') -or $source.Contains('aiControlStore(appContext)') -or ([regex]::Matches($source, 'context\.installedSettings\.data').Count -ne 3)) { throw '未能隔离界面偏好' }
Write-IsolatedSource $prefs $source
Get-ChildItem -LiteralPath "$repo/app/src/main/java" -Recurse -File -Filter '*.kt' | ForEach-Object {
    $relative = [IO.Path]::GetRelativePath($repo, $_.FullName).Replace('\','/')
    if ($relative -ne $database -and $relative -ne $prefs) {
        Write-IsolatedSource $relative (Read-ProjectSource $relative)
    }
}
Get-ChildItem -LiteralPath "$stage/app/src/main/java" -Recurse -File -Filter '*.kt' | ForEach-Object {
    $relative = [IO.Path]::GetRelativePath($stage, $_.FullName).Replace('\','/')
    if ($relative -ne "$pkg/qa/A11ySamples.kt" -and !(Test-Path -LiteralPath "$repo/$relative")) {
        throw "检测到过期样本源码 $relative，请使用干净的构建目录"
    }
}
Write-Output '已准备独立的内存样本工程 build/a11y-device。须单独构建，禁止分发。'
