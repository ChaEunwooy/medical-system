# 医路通（SmartTriage）一键启动脚本
$ErrorActionPreference = "Stop"

foreach ($svcName in @("MySQL80", "Memurai")) {
    $svc = Get-Service -Name $svcName -ErrorAction SilentlyContinue
    if ($null -ne $svc -and $svc.Status -ne "Running") {
        Write-Host "正在启动服务: $svcName ..." -ForegroundColor Cyan
        Start-Service -Name $svcName
    } elseif ($null -ne $svc) {
        Write-Host "服务已运行: $svcName" -ForegroundColor Green
    }
}

$ollamaExe = "$env:LOCALAPPDATA\Programs\Ollama\ollama.exe"
if (-not (Test-Path $ollamaExe)) {
    $cmd = Get-Command ollama -ErrorAction SilentlyContinue
    if ($cmd) { $ollamaExe = $cmd.Source } else { $ollamaExe = $null }
}
if ($ollamaExe) {
    $ollamaAlive = $false
    try {
        Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/tags" -TimeoutSec 2 | Out-Null
        $ollamaAlive = $true
    } catch {}
    if (-not $ollamaAlive) {
        Write-Host "正在启动本地 Ollama 服务..." -ForegroundColor Cyan
        Start-Process -FilePath $ollamaExe -ArgumentList "serve" -WindowStyle Hidden
        Start-Sleep -Seconds 3
    }
    Write-Host "正在预热本地模型 qwen3-triage:1.7b ..." -ForegroundColor Cyan
    try {
        $body = '{"model":"qwen3-triage:1.7b","keep_alive":"30m","messages":[]}'
        Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/chat" -Method Post -Body $body -ContentType "application/json" -TimeoutSec 15 | Out-Null
        Write-Host "本地模型 qwen3-triage:1.7b 已就绪" -ForegroundColor Green
    } catch {
        Write-Host "本地模型预热跳过，后端将按需加载或自动降级" -ForegroundColor Yellow
    }
}

Write-Host "正在启动 SmartTriage 后端服务 (http://localhost:8080)..." -ForegroundColor Cyan
mvn spring-boot:run
