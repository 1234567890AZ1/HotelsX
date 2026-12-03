# HotelsX 版本归档（Windows）
# 本文件必须保存为「UTF-8 带 BOM」，否则 Windows PowerShell 5.1 会按系统 ANSI 码页读取，中文会乱码。
# 作用：把 target 下最新的 HotelsX-<版本>.jar 复制到本地「全版本」归档目录。

param(
    # 归档目录；不传则默认 桌面\Hotels
    [string]$Destination = '',
    # 产物来源目录；不传则默认 项目根目录\target
    [string]$Source = '',
    # 先执行构建，再归档
    [switch]$Build,
    # 目标文件已存在且内容不同时，强制覆盖
    [switch]$Force
)

Set-Location -LiteralPath $PSScriptRoot

Write-Host ""
Write-Host "=========================================================="
Write-Host "  HotelsX 版本归档"
Write-Host "=========================================================="
Write-Host ""

if (-not $Destination) {
    $Destination = Join-Path ([Environment]::GetFolderPath('Desktop')) 'Hotels'
}
if (-not $Source) {
    $Source = Join-Path $PSScriptRoot 'target'
}

# ---------- 1. 可选：先构建 ----------
if ($Build) {
    $buildScript = Join-Path $PSScriptRoot 'build.ps1'
    if (-not (Test-Path -LiteralPath $buildScript)) {
        Write-Host "[错误] 找不到 build.ps1，无法先执行构建。" -ForegroundColor Red
        Write-Host ""
        exit 1
    }

    Write-Host "[1/3] 先执行构建（-Build）"
    Write-Host ""
    & $buildScript
    if ($LASTEXITCODE -ne 0) {
        Write-Host ""
        Write-Host "[错误] 构建失败，已终止归档。" -ForegroundColor Red
        Write-Host ""
        exit $LASTEXITCODE
    }
    Write-Host ""
} else {
    Write-Host "[1/3] 跳过构建（只归档已有产物；要连构建一起做请加 -Build）"
}

# ---------- 2. 找到最新产物 ----------
Write-Host "[2/3] 在 $Source 中查找插件 jar"

if (-not (Test-Path -LiteralPath $Source)) {
    Write-Host "[错误] 产物目录不存在：$Source" -ForegroundColor Red
    Write-Host "        请先运行 build.bat 生成 jar，或改用 -Build。"
    Write-Host ""
    exit 1
}

# 排除 Maven Shade 的 -shaded 副本和 original- 原始包，只留最终插件包
$jar = Get-ChildItem -LiteralPath $Source -Filter 'HotelsX-*.jar' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch '^original-' -and $_.Name -notmatch '-shaded\.jar$' } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1

if (-not $jar) {
    Write-Host "[错误] 没有找到 HotelsX-*.jar。" -ForegroundColor Red
    Write-Host "        请先运行 build.bat 生成 jar，或改用 -Build。"
    Write-Host ""
    exit 1
}

$jarVersion = $null
if ($jar.BaseName -match '^HotelsX-(.+)$') { $jarVersion = $Matches[1] }

Write-Host "        最新产物：$($jar.Name)（$([math]::Round($jar.Length / 1KB, 1)) KB）"

# 与 pom.xml 的版本号交叉校验，防止归档到旧包
$pomVersion = $null
$pomPath = Join-Path $PSScriptRoot 'pom.xml'
if (Test-Path -LiteralPath $pomPath) {
    $first = Select-String -LiteralPath $pomPath -Pattern '<version>' | Select-Object -First 1
    if ($first -and $first.Line -match '<version>([^<]+)</version>') { $pomVersion = $Matches[1] }
}

if ($pomVersion -and $jarVersion -and ($pomVersion -ne $jarVersion)) {
    Write-Host ""
    Write-Host "[提示] jar 版本 $jarVersion 与 pom.xml 版本 $pomVersion 不一致。" -ForegroundColor Yellow
    Write-Host "       如果这不是你想要的版本，先运行 build.bat 重新构建。"
}

# ---------- 3. 复制到归档目录 ----------
Write-Host "[3/3] 复制到归档目录：$Destination"

if (-not (Test-Path -LiteralPath $Destination)) {
    New-Item -ItemType Directory -Path $Destination -Force | Out-Null
    Write-Host "        目录不存在，已自动创建。"
}

$targetFile = Join-Path $Destination $jar.Name
$existing = Get-Item -LiteralPath $targetFile -ErrorAction SilentlyContinue

if ($existing) {
    $oldHash = (Get-FileHash -LiteralPath $existing.FullName -Algorithm SHA256).Hash
    $newHash = (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash
    if ($oldHash -eq $newHash) {
        Write-Host ""
        Write-Host "=========================================================="
        Write-Host "  跳过：$($jar.Name) 已在归档目录，且内容完全一致"
        Write-Host "  位置: $targetFile"
        Write-Host "=========================================================="
        Write-Host ""
        exit 0
    }
    if (-not $Force) {
        Write-Host ""
        Write-Host "[提示] 归档目录里已存在同名文件但内容不同：$($jar.Name)" -ForegroundColor Yellow
        Write-Host "       确认要覆盖请加 -Force，例如："
        Write-Host "         .\archive.ps1 -Force"
        Write-Host ""
        exit 2
    }
    Write-Host "        已存在同名文件，按 -Force 覆盖。"
}

Copy-Item -LiteralPath $jar.FullName -Destination $targetFile -Force
$copied = Get-Item -LiteralPath $targetFile

$count = (Get-ChildItem -LiteralPath $Destination -Filter '*.jar' -File -ErrorAction SilentlyContinue | Measure-Object).Count

Write-Host ""
Write-Host "=========================================================="
Write-Host "  归档完成"
Write-Host "  文件: $($copied.FullName)"
Write-Host "  大小: $([math]::Round($copied.Length / 1KB, 1)) KB"
Write-Host "  归档目录现有 $count 个 jar"
Write-Host "=========================================================="
Write-Host ""
exit 0
