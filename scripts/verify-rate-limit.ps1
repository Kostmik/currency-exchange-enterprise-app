param([string]$GatewayUrl='http://localhost:8088')
$ErrorActionPreference='Stop'
$session = & "$PSScriptRoot/open-course-session.ps1" -GatewayUrl $GatewayUrl
$null = & "$PSScriptRoot/set-network-fault.ps1" -Mode NORMAL
$null = & "$PSScriptRoot/set-diagnostic-mode.ps1" -Mode NORMAL
$results = @(foreach ($i in 1..8) {
    & "$PSScriptRoot/invoke-rate.ps1" -GatewayUrl $GatewayUrl -Session $session -CurrencyCode USD
})
$limited = @($results | Where-Object {$_.StatusCode -eq 200 -and $_.Body.reason -eq 'RATE_LIMIT'}).Count
if ($limited -eq 0) { throw 'Ожидался RATE_LIMIT. Запустите только exchange-service с профилем limiter-demo.' }
# Пропускаем полный период. Точное число допусков в коротком опыте зависит от границы периодов.
Start-Sleep -Seconds 31
$recovered = & "$PSScriptRoot/invoke-rate.ps1" -GatewayUrl $GatewayUrl -Session $session -CurrencyCode USD
if ($recovered.StatusCode -ne 200 -or $recovered.Body.degraded) { throw 'После обновления разрешений нормальный ответ не восстановился.' }
[pscustomobject]@{Status='OK';RateLimited=$limited;Recovered=$recovered.StatusCode;Degraded=$recovered.Body.degraded}
