# 联机验收：独立服务端 + 客户端，三个阶段各启动一次两端。服务端缺失时自动下载官方服务端包。
#   BOTH          两端都装本 mod：客户端进服跑完全部合成场景（结果由服务端判定）
#   NO_SERVER_MOD 只有客户端装：沿用 BOTH 留下的世界，打开终端、发起合成链不出错，Ctrl 点击下单可用
#   NO_CLIENT_MOD 只有服务端装：客户端能进服并停留 60 秒不掉线
# 用法：pwsh scripts/autotest-server.ps1 [-Version 2.9.3] [-Phase BOTH,...] [-LatencyMs 200] [-SkipBuild]
# 前提：Prism 里已有客户端实例 GTNH-<版本>-Test。启动服务端即表示同意 Minecraft EULA。
# 退出码：0 = PASS，1 = FAIL / 超时
param(
    [string]$Version = '2.9.3',
    [string]$ServerDir = "D:\mc\GTNH-$Version-Server-Test",
    [string]$Instance = "D:\mc\Prism-GTNH\instances\GTNH-$Version-Test",
    [string]$Prism = 'D:\mc\Prism-GTNH\prismlauncher.exe',
    [string]$Java = 'D:\mc\Prism-GTNH\java\java-runtime-epsilon\bin\java.exe',
    [string[]]$Phase = @('BOTH', 'NO_SERVER_MOD', 'NO_CLIENT_MOD'),
    [int]$Port = 25599,
    [int]$ProxyPort = 25600, # 客户端实际连接的本地中转端口，见 DelayProxy.java
    [int]$LatencyMs = 0, # 模拟网络的单程延迟，游戏内 ping 约为两倍
    [int]$TimeoutMinutes = 20,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$player = 'AE2Test' # 离线模式的测试玩家名
$world = 'ae2neichain-autotest'
$console = Join-Path $ServerDir 'logs/autotest-console.log'
$instanceName = Split-Path -Leaf $Instance
# pwsh -File 传进来的 A,B 是一个字符串，这里拆开
$Phase = @($Phase -split ',')
$unknown = @($Phase | Where-Object { $_ -notin 'BOTH', 'NO_SERVER_MOD', 'NO_CLIENT_MOD' })
if ($unknown) { throw "未知阶段: $($unknown -join ', ')" }

function Get-GameProcess { Get-Process javaw -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like 'GT: New Horizons*' } }

function Install-Server {
    if (Test-Path (Join-Path $ServerDir 'mods')) { return }
    if ((Test-Path $ServerDir) -and (Get-ChildItem $ServerDir -Force)) { throw "$ServerDir 已存在但不是服务端目录" }
    $name = "GT_New_Horizons_${Version}_Server_Java_17-26.zip"
    $sub = if ($Version -match 'beta|RC') { 'betas/' } else { '' }
    $zip = Join-Path (Split-Path -Parent $ServerDir) $name
    if (-not (Test-Path $zip)) {
        "下载服务端包 $name ..." | Out-Host
        Invoke-WebRequest "https://downloads.gtnewhorizons.com/ServerPacks/$sub$name" -OutFile "$zip.part"
        Move-Item "$zip.part" $zip
    }
    Expand-Archive $zip -DestinationPath $ServerDir
}

# 只改验收需要的项，其余保留整合包默认值
function Set-ServerProperties {
    $wanted = [ordered]@{
        'online-mode' = 'false'; 'white-list' = 'false'; 'server-ip' = '127.0.0.1'; 'server-port' = "$Port"
        'level-name' = $world; 'level-type' = 'FLAT'; 'level-seed' = '20261108'; 'gamemode' = '1'; 'force-gamemode' = 'true'
        'difficulty' = '0'; 'spawn-monsters' = 'false'; 'spawn-protection' = '0'; 'view-distance' = '6'
    }
    $file = Join-Path $ServerDir 'server.properties'
    $lines = @(Get-Content $file | Where-Object { $_ -notmatch '^([^#=]+)=' -or -not $wanted.Contains($Matches[1]) })
    Set-Content $file ($lines + @($wanted.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }))
    Set-Content (Join-Path $ServerDir 'eula.txt') 'eula=true'
}

function Start-Server {
    New-Item -ItemType Directory -Force (Split-Path -Parent $console) | Out-Null
    Remove-Item $console -ErrorAction SilentlyContinue
    $info = [System.Diagnostics.ProcessStartInfo]::new('cmd.exe')
    # 控制台输出直接重定向到文件（避免管道写满卡住服务端），标准输入留给脚本发命令
    $info.Arguments = "/s /c `"`"$Java`" -Xms4G -Xmx6G -Dfml.readTimeout=180 -Dfml.queryResult=confirm @java9args.txt -jar lwjgl3ify-forgePatches.jar nogui > `"$console`" 2>&1`""
    $info.WorkingDirectory = $ServerDir
    $info.UseShellExecute = $false
    $info.RedirectStandardInput = $true
    $server = [System.Diagnostics.Process]::Start($info)
    $deadline = (Get-Date).AddMinutes($TimeoutMinutes)
    while (-not (Test-Console 'Done \(')) {
        if ($server.HasExited) { throw "服务端启动失败，见 $console" }
        if ((Get-Date) -gt $deadline) { $server.Kill($true); throw "服务端启动超时，见 $console" }
        Start-Sleep -Seconds 2
    }
    $server
}

function Test-Console([string]$pattern) { (Test-Path $console) -and [bool](Select-String -Path $console -Pattern $pattern -Quiet) }

function Stop-Server($server) {
    if (-not $server -or $server.HasExited) { return }
    $server.StandardInput.WriteLine('stop')
    if (-not $server.WaitForExit(180000)) { $server.Kill($true); '服务端未能正常关闭，已强制结束' | Out-Host }
}

function Get-NewLog([string]$gameDir, [datetime]$since) {
    Get-ChildItem (Join-Path $gameDir 'logs/ae2neichain') -Filter '*.log' -ErrorAction SilentlyContinue |
        Where-Object { $_.LastWriteTime -ge $since } | Sort-Object LastWriteTime | ForEach-Object { Get-Content $_.FullName }
}

# 启动两端并等客户端结束；返回两端的调试日志行与失败原因
function Invoke-Phase([string]$name) {
    $withClientMod = $name -ne 'NO_CLIENT_MOD'
    $serverMods = Join-Path $ServerDir 'mods'
    $clientMods = Join-Path $Instance '.minecraft/mods'
    & "$here/deploy.ps1" -Instance $ServerDir -Debug | Out-Null
    & "$here/deploy.ps1" -Instance $Instance -AutoTest:$withClientMod -Remote -Debug | Out-Null
    if ($name -eq 'NO_SERVER_MOD') { Remove-Item (Join-Path $serverMods 'ae2neichain-*.jar') }
    if ($name -eq 'NO_CLIENT_MOD') { Remove-Item (Join-Path $clientMods 'ae2neichain-*.jar') }
    if ($name -eq 'BOTH') { Remove-Item (Join-Path $ServerDir $world) -Recurse -Force -ErrorAction SilentlyContinue }

    $since = Get-Date
    $failures = @()
    $server = $null
    try {
        "[$name] 启动服务端 ..." | Out-Host
        $server = Start-Server
        "[$name] 启动客户端 ..." | Out-Host
        Start-Process -FilePath $Prism -ArgumentList '--launch', $instanceName, '--offline', $player, '--server', "127.0.0.1:$ProxyPort"

        $deadline = (Get-Date).AddMinutes($TimeoutMinutes)
        $seenGame = $false
        $joinedAt = $null
        while ($true) {
            Start-Sleep -Seconds 2
            if ((Get-Date) -gt $deadline) { $failures += '超时'; break }
            if ($server.HasExited) { $failures += '服务端意外退出'; break }
            if (-not $joinedAt -and (Test-Console "$player joined the game")) {
                $joinedAt = Get-Date
                $server.StandardInput.WriteLine("op $player")
                "[$name] 玩家已进服" | Out-Host
            }
            $game = Get-GameProcess
            if ($game) { $seenGame = $true }
            if ($seenGame -and -not (Get-Process javaw -ErrorAction SilentlyContinue)) { break }
            # 没装 mod 的客户端不会自己退出：停留 60 秒没掉线即可
            if (-not $withClientMod -and $joinedAt -and ((Get-Date) - $joinedAt).TotalSeconds -ge 60) {
                if (Test-Console "$player (lost connection|left the game)") { $failures += '客户端进服后掉线' }
                if (-not (Get-GameProcess)) { $failures += '客户端进服后退出' }
                break
            }
        }
        if (-not $joinedAt) { $failures += '客户端没有进服' }
    } finally {
        Get-GameProcess | Stop-Process -Force
        Stop-Server $server
    }

    $crashes = @($ServerDir, (Join-Path $Instance '.minecraft') | ForEach-Object {
            Get-ChildItem (Join-Path $_ 'crash-reports') -File -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -ge $since }
        })
    if ($crashes) { $failures += "出现崩溃报告: $($crashes.FullName -join ', ')" }
    Copy-Item $console (Join-Path $ServerDir "logs/autotest-console-$name.log") -Force
    @{
        Client   = @(Get-NewLog (Join-Path $Instance '.minecraft') $since)
        Server   = @(Get-NewLog $ServerDir $since)
        Failures = $failures
    }
}

if (Get-GameProcess) { throw 'GTNH 游戏正在运行，请先关闭再执行联机验收' }
if (Get-NetTCPConnection -LocalPort $Port, $ProxyPort -State Listen -ErrorAction SilentlyContinue) { throw "端口 $Port 或 $ProxyPort 已被占用" }
if (-not (Test-Path (Join-Path $Instance '.minecraft'))) { throw "找不到客户端实例 $Instance" }
if (-not $SkipBuild) { & "$here/build.ps1" | Out-Host }
Install-Server
Set-ServerProperties

# 两端都装时要通过的项目，与 autotest.ps1 一致
$chains = 'WOOD', 'GT_ME', 'GT_INV', 'GT_BREAK', 'GT_FULL'
$required = @{
    BOTH          = $chains + 'NEE_ORDER' + 'PLAYER_INV'
    NO_SERVER_MOD = 'PLAYER_INV', 'WOOD', 'NEE_ORDER'
    NO_CLIENT_MOD = @()
}
$results = [ordered]@{}
$proxy = $null
try {
    # 让服务端首个回应晚 2 秒到达，避开 Forge 启动直连的握手竞态
    $proxy = Start-Process -FilePath $Java -ArgumentList "`"$here/DelayProxy.java`"", $ProxyPort, $Port, 2000, $LatencyMs -NoNewWindow -PassThru
    foreach ($name in @('BOTH', 'NO_SERVER_MOD', 'NO_CLIENT_MOD' | Where-Object { $_ -in $Phase })) {
        $run = Invoke-Phase $name
        # 游戏偶尔在启动阶段原生崩溃（SDL3.dll），与被测内容无关：没进服就退出时重试一次
        if ($run.Failures -contains '客户端没有进服' -and $run.Failures -notcontains '超时') {
            "[$name] 客户端没有进服就退出，重试一次" | Out-Host
            $run = Invoke-Phase $name
        }
        $all = $run.Client + $run.Server
        $failures = @($run.Failures)
        $all | Where-Object { $_ -cmatch 'AUTOTEST|CHAINTEST|CHAINSUMMARY|REPORT|合成请求|包装 overlay|服务端已安装|ERROR|WARN' } | Out-Host
        $missing = @($required[$name] | Where-Object { -not ($all -match "AUTOTEST RESULT PASS $_ ") })
        if ($missing) { $failures += "未通过: $($missing -join ', ')" }
        if ($all -match 'AUTOTEST RESULT FAIL') { $failures += '日志中有 FAIL' }
        if ($name -eq 'BOTH') {
            $summaries = @($run.Client -match 'CHAINSUMMARY \[合成链\] 完成').Count
            if ($summaries -lt $chains.Count) { $failures += "合成链完成汇总只有 $summaries 条" }
        }
        if ($name -eq 'NO_SERVER_MOD' -and ($all -match '服务端已安装|合成请求|CHAINSESSION')) { $failures += '服务端未装 mod，客户端却接管了合成链' }
        $results[$name] = $failures
    }
} finally {
    if ($proxy -and -not $proxy.HasExited) { $proxy.Kill() }
    # 两端恢复为装有当前版本的普通调试模式
    & "$here/deploy.ps1" -Instance $ServerDir -Debug | Out-Null
    & "$here/deploy.ps1" -Instance $Instance -Debug | Out-Null
}

$results.GetEnumerator() | ForEach-Object { "$($_.Key): $(if ($_.Value) { 'FAIL（' + ($_.Value -join '；') + '）' } else { 'PASS' })" }
if ($results.Values | Where-Object { $_ }) { "==== 结果: FAIL（服务端控制台日志在 $ServerDir\logs）"; exit 1 }
"==== 结果: PASS"
exit 0
