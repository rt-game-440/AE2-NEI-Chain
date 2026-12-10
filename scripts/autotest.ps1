# 全自动验收：构建 → 部署（autoTest 模式）→ 启动 GTNH 实例 → 等待游戏自测并自动退出 → 输出结果
# 退出码：0 = PASS，1 = FAIL / 超时
param(
    [string]$Instance = 'D:\mc\Prism-GTNH\instances\GTNH-2.9.0-FieldTest',
    [string]$Prism = 'D:\mc\Prism-GTNH\prismlauncher.exe',
    [int]$TimeoutMinutes = 20,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$Required = 'WOOD', 'GT_ME' # 必须通过的场景
$Known = 'GT_INV' # 已知失败（issue #4），只报告结果；修复后移到 $Required
$missing = $Required
$instanceName = Split-Path -Leaf $Instance
$logDir = Join-Path $Instance '.minecraft/logs/ae2neichain'

if (Get-Process javaw -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like 'GT: New Horizons*' }) {
    throw 'GTNH 游戏正在运行，请先关闭再执行自动验收'
}
if (-not $SkipBuild) { & "$here/build.ps1" | Out-Host }
& "$here/deploy.ps1" -Instance $Instance -AutoTest | Out-Host

$startTime = Get-Date
Start-Process -FilePath $Prism -ArgumentList '--launch', $instanceName
"已启动 $instanceName，等待自测结果（最长 $TimeoutMinutes 分钟）..."

$deadline = $startTime.AddMinutes($TimeoutMinutes)
$seenGame = $false
try {
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 5
        $log = Get-ChildItem $logDir -Filter '*.log' -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -ge $startTime } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
        $game = Get-Process javaw -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like 'GT: New Horizons*' }
        if ($game) { $seenGame = $true }
        if ($seenGame -and -not $game -and (Get-Process javaw -ErrorAction SilentlyContinue).Count -eq 0) { break }
    }
} finally {
    # 恢复为普通调试模式，避免下次正常启动时又自动跑测试
    & "$here/deploy.ps1" -Instance $Instance -Debug | Out-Null
}

if ($log) {
    "---- 调试日志: $($log.FullName)"
    Select-String -Path $log.FullName -Pattern 'AUTOTEST|CHAINTEST|场景|CHAINSUMMARY|REPORT|RECENT|合成请求|包装 overlay|ERROR' | ForEach-Object { $_.Line }
    # 聊天栏汇总的“完成”条数不能少于必须通过的场景数
    $missing = @($Required | Where-Object { -not (Select-String -Path $log.FullName -Pattern "AUTOTEST RESULT PASS $_ " -Quiet) })
    $summaries = @(Select-String -Path $log.FullName -Pattern 'CHAINSUMMARY \[合成链\] 完成').Count
    foreach ($name in $Known) {
        $state = if (Select-String -Path $log.FullName -Pattern "AUTOTEST RESULT PASS $name " -Quiet) { '通过（可移出已知失败）' } else { '未通过（已知问题）' }
        "---- $name : $state"
    }
}
if ($missing.Count -eq 0 -and $summaries -ge $Required.Count) { "==== 结果: PASS"; exit 0 }
"==== 结果: FAIL（未通过: $($missing -join ', ')，完成汇总 $summaries）"
exit 1
