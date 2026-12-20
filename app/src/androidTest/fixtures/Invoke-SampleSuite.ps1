#Requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^[\w.:-]+$')][string]$Serial,
    [ValidateRange(1,16)][int[]]$Cases = (1..16),
    [string]$Adb = 'adb',
    [switch]$VerifyMapFocus
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$OutputEncoding = [Console]::OutputEncoding
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/../../../..").Path
$fixtures = Join-Path $root 'build/a11y-device/app/build/outputs/apk/release/app-release.apk'
$tests = Join-Path $root 'app/src/androidTest/blackbox/build/outputs/apk/debug/chuxingdazi-a11y-blackbox-debug.apk'
$app = 'com.visualzyzy.chuxingdazi'
$runner = 'com.visualzyzy.chuxingdazi.accessibilitytest'
$classes = Join-Path $root 'app/src/androidTest/java/com/visualzyzy/chuxingdazi/a11y/nodes'

function Assert-SampleApk([string]$id, [string]$localApk) {
    $remote = @(& $Adb -s $Serial shell pm path $id | Where-Object { $_ -match '^package:/data/app/.+/base\.apk$' })
    if ($remote.Count -ne 1) { throw "请先核对已安装的 $id" }
    $path = $remote[0].Substring(8)
    $digest = ((& $Adb -s $Serial shell sha256sum $path) -split '\s+')[0]
    if ($digest -ne (Get-FileHash -LiteralPath $localApk).Hash) { throw "当前 $id 与隔离测试构建不匹配" }
}
Assert-SampleApk $app $fixtures
Assert-SampleApk $runner $tests
$failures = @()
foreach ($i in $Cases) {
    $key = 'T{0:d2}' -f $i
    $class = @(Get-ChildItem -LiteralPath $classes -Filter "$key*NodeTest.kt")
    if ($class.Count -ne 1) { throw "用例不唯一 $key" }
    $test = "$app.a11y.nodes." + $class[0].BaseName
    $power = & $Adb -s $Serial shell dumpsys power | Select-String 'mWakefulness=Awake'
    if (!$power) { throw '屏幕未唤醒，暂停测试' }
    # 冷启动可重置进程内的虚构样本，禁止清除应用存储。
    & $Adb -s $Serial shell am force-stop $app
    if ($LASTEXITCODE -ne 0) { throw '无法重置测试进程' }
    $instrumentationArgs = @(
        '-e', 'class', $test,
        '-e', 'sampleSet', $key,
        '-e', 'fixtureData', 'fictional',
        '-e', 'placeEnvironment', 'isolated',
        '-e', 'tripEnvironment', 'isolated',
        '-e', 'routeEnvironment', 'isolated'
    )
    if ($VerifyMapFocus -and $i -eq 12) {
        $instrumentationArgs += '-e', 'verifyMapFocus', 'true'
    }
    $out = @(& $Adb -s $Serial shell am instrument -w -r @instrumentationArgs "$runner/androidx.test.runner.AndroidJUnitRunner")
    $codes = @($out | Where-Object { $_ -match '^INSTRUMENTATION_STATUS_CODE:' })
    if ($LASTEXITCODE -eq 0 -and ($codes -match ':\s*1$') -and ($codes -match ':\s*0$') -and !($codes -match ':\s*-\d+$') -and ($out -match 'INSTRUMENTATION_CODE: -1')) {
        Write-Output "$key PASS"
    } else {
        $failures += $key
        Write-Output "$key FAIL"
        $out | Where-Object { $_ -match '^INSTRUMENTATION_STATUS: stack=|^INSTRUMENTATION_RESULT: shortMsg=|^\s+at com\.visualzyzy\.chuxingdazi\.a11y\.nodes\.' } | Select-Object -First 7
    }
}
if ($failures.Count) { Write-Output ("未通过 " + ($failures -join ' ')); exit 1 }
