# 把构建产物复制到 GTNH 测试实例或服务端的 mods 目录（替换旧版本），并设置调试/自动验收开关
param(
    [string]$Instance = 'D:\mc\Prism-GTNH\instances\GTNH-2.9.0-FieldTest',
    [switch]$Debug,
    [switch]$AutoTest,
    [switch]$Remote # 联机验收：客户端进服后自测，不创建本地世界
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Get-ChildItem "$root/build/libs/ae2neichain-*.jar" | Where-Object { $_.Name -notmatch '-(dev|sources)\.jar$' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $jar) { throw '找不到构建产物，请先运行 scripts/build.ps1' }
# 客户端实例的游戏目录在 .minecraft 下，服务端就是根目录本身
$game = Join-Path $Instance '.minecraft'
if (-not (Test-Path $game)) { $game = $Instance }
$mods = Join-Path $game 'mods'
Get-ChildItem $mods -Filter 'ae2neichain-*.jar' -ErrorAction SilentlyContinue | Remove-Item -Force
Copy-Item $jar.FullName $mods
"已部署: $(Join-Path $mods $jar.Name)"

function Set-CfgBool([string]$text, [string]$key, [bool]$value) {
    $v = $value.ToString().ToLower()
    if ($text -match "B:$key=(true|false)") { return $text -replace "B:$key=(true|false)", "B:$key=$v" }
    return $text -replace 'general \{', "general {`n    B:$key=$v"
}
$cfg = Join-Path $game 'config/ae2neichain.cfg'
$text = if (Test-Path $cfg) { Get-Content $cfg -Raw } else { "general {`n}`n" }
$text = Set-CfgBool $text 'debug' ([bool]($Debug -or $AutoTest))
$text = Set-CfgBool $text 'autoTest' ([bool]$AutoTest)
$text = Set-CfgBool $text 'autoTestRemote' ([bool]($AutoTest -and $Remote))
Set-Content $cfg $text -Encoding UTF8 -NoNewline
"debug=$([bool]($Debug -or $AutoTest)) autoTest=$([bool]$AutoTest)"
