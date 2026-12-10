param([string]$GatewayUrl = 'http://localhost:8088')
$ErrorActionPreference = 'Stop'
$foreignToxics = @((Invoke-RestMethod http://localhost:8474/proxies/rates -UserAgent 'currency-exchange-lab08').toxics |
    Where-Object name -ne 'currency-exchange-lab08-latency')
if ($foreignToxics.Count) { throw 'В proxy настроены сторонние toxics.' }
$session = & "$PSScriptRoot/open-course-session.ps1" -GatewayUrl $GatewayUrl
function Call-Journey {
    & "$PSScriptRoot/invoke-rate.ps1" -GatewayUrl $GatewayUrl -Session $session -CurrencyCode USD
}
function Assert-Attempts($Journey, [int]$Expected) {
    $file = Join-Path (Split-Path $PSScriptRoot -Parent) 'runtime-logs/exchange-service.log'
    $events = @(Get-Content -LiteralPath $file | ForEach-Object {$_ | ConvertFrom-Json} |
        Where-Object {$_.requestId -eq $Journey.RequestId -and $_.event -eq 'rate.attempt'})
    if ($events.Count -ne $Expected) { throw "Для $($Journey.RequestId) ожидалось $Expected попыток, получено $($events.Count)." }
}
$null = & "$PSScriptRoot/set-diagnostic-mode.ps1" -Mode NORMAL
$null = & "$PSScriptRoot/set-network-fault.ps1" -Mode NORMAL
try {
    $normal = Call-Journey
    if ($normal.StatusCode -ne 200 -or $normal.Body.degraded) { throw 'Исходный путь не работает.' }
    Assert-Attempts $normal 1
    $null = & "$PSScriptRoot/set-network-fault.ps1" -Mode LATENCY
    $slow = Call-Journey
    if ($slow.StatusCode -ne 200 -or $slow.Body.reason -ne 'DEPENDENCY_TIMEOUT' -or $null -ne $slow.Body.rate) {
        throw 'Ожидался частичный ответ DEPENDENCY_TIMEOUT без курса.'
    }
    Assert-Attempts $slow 2
    $null = & "$PSScriptRoot/set-network-fault.ps1" -Mode DISCONNECT
    $disconnected = Call-Journey
    if ($disconnected.StatusCode -ne 200 -or $disconnected.Body.reason -ne 'DEPENDENCY_UNAVAILABLE') {
        throw 'Ожидался частичный ответ DEPENDENCY_UNAVAILABLE после отключения сети.'
    }
    Assert-Attempts $disconnected 2
} finally {
    $null = & "$PSScriptRoot/set-network-fault.ps1" -Mode NORMAL
}
$recovered = Call-Journey
if ($recovered.StatusCode -ne 200 -or $recovered.Body.degraded) { throw 'Путь не восстановился.' }
Assert-Attempts $recovered 1

# Прозрачный TCP-proxy не создаёт spans; у exchange должны быть два HTTP client spans одной трассы.
$attempts = @()
for ($i=0; $i -lt 15; $i++) {
    $response = Invoke-WebRequest "http://localhost:3200/api/traces/$($slow.TraceId)" `
        -Headers @{Accept='application/json'} -SkipHttpErrorCheck
    if ($response.StatusCode -eq 200) {
        $trace = $response.Content | ConvertFrom-Json
        $attempts = @(foreach ($batch in (@($trace.batches) + @($trace.resourceSpans))) {
            $service = ($batch.resource.attributes | Where-Object key -eq 'service.name').value.stringValue
            if ($service -eq 'exchange-service') {
                foreach($scope in (@($batch.scopeSpans)+@($batch.instrumentationLibrarySpans))) {
                    $scope.spans | Where-Object {$_.kind -eq 'SPAN_KIND_CLIENT' -and $_.name -match '(?i)^http '}
                }
            }
        })
        if ($attempts.Count -eq 2) { break }
    }
    Start-Sleep -Seconds 2
}
if ($attempts.Count -ne 2 -or @($attempts.spanId | Sort-Object -Unique).Count -ne 2) {
    throw 'Tempo не подтвердил два разных HTTP client spans.'
}
if (@($attempts | Where-Object {$_.status.code -eq 'STATUS_CODE_ERROR'}).Count -ne 2) {
    throw 'Тайм-ауты не отмечены ошибками в трассе.'
}
function Get-BreakerState {
    $metrics = (Invoke-WebRequest http://localhost:9080/actuator/prometheus).Content
    $match = [regex]::Match($metrics, '(?m)^exchange_rates_breaker_state\{[^}]*state="(closed|open|half_open)"[^}]*\}\s+1(?:\.0)?\s*$')
    if (!$match.Success) { throw 'В метриках не найдено состояние circuit breaker.' }
    $match.Groups[1].Value
}
# Заполняем окно успешными результатами перед новым экспериментом.
foreach ($i in 1..10) {
    $value = Call-Journey
    if ($value.StatusCode -ne 200 -or $value.Body.degraded) { throw 'Защита не в исходном состоянии.' }
}

$created = & "$PSScriptRoot/send-demo-exchange.ps1" -GatewayUrl $GatewayUrl -Session $session
if ($created.StatusCode -ne 201) { throw 'Не удалось создать обмен до сбоя.' }
try {
    $null = & "$PSScriptRoot/set-diagnostic-mode.ps1" -Mode FAIL -Seconds 90
    for ($i=0; $i -lt 12 -and (Get-BreakerState) -ne 'open'; $i++) { $null = Call-Journey }
    if ((Get-BreakerState) -ne 'open') { throw 'Circuit breaker не открылся.' }
    $blocked = Call-Journey
    if ($blocked.Body.reason -ne 'CIRCUIT_OPEN') { throw 'Ожидался ответ CIRCUIT_OPEN.' }
    Assert-Attempts $blocked 0
    $failed = & "$PSScriptRoot/send-demo-exchange.ps1" -GatewayUrl $GatewayUrl -Session $session
    if ($failed.StatusCode -ne 503) { throw "Новый обмен при отсутствии курса вернул $($failed.StatusCode)." }
    $replayed = & "$PSScriptRoot/send-demo-exchange.ps1" -GatewayUrl $GatewayUrl -Session $session -Key $created.Key
    if ($replayed.StatusCode -ne 200 -or $replayed.Body.exchangeId -ne $created.Body.exchangeId) {
        throw 'Повтор сохранённого обмена не должен зависеть от сервиса курсов.'
    }
    $invalid = Invoke-WebRequest -WebSession $session "$GatewayUrl/api/rates/12" -SkipHttpErrorCheck
    if ($invalid.StatusCode -ne 400) { throw 'Защита скрыла невалидный код валюты.' }
    if ((Invoke-RestMethod "$GatewayUrl/readyz").status -ne 'UP') { throw 'Независимый маршрут шлюза недоступен.' }
} finally {
    $null = & "$PSScriptRoot/set-diagnostic-mode.ps1" -Mode NORMAL
}
Start-Sleep -Seconds 11
$probe = Call-Journey
$firstState = Get-BreakerState
$probe2 = Call-Journey
if ($probe.Body.degraded -or $probe2.Body.degraded -or $firstState -ne 'half_open' -or (Get-BreakerState) -ne 'closed') {
    throw 'Ожидались две успешные пробы с переходом HALF_OPEN → CLOSED.'
}
try {
    $null = & "$PSScriptRoot/set-diagnostic-mode.ps1" -Mode SLOW -Seconds 30
    $burst = @(& "$PSScriptRoot/invoke-rate-burst.ps1" -GatewayUrl $GatewayUrl -Session $session)
    $capacityRejected = @($burst | Where-Object Reason -eq 'CAPACITY_LIMIT').Count
    if ($capacityRejected -eq 0 -or @($burst | Where-Object StatusCode -ne 200).Count) { throw 'Не подтверждена деградация при заполнении bulkhead.' }
} finally {
    $null = & "$PSScriptRoot/set-diagnostic-mode.ps1" -Mode NORMAL
}
[pscustomobject]@{Status='OK';Timeout=$slow.Body.reason;TimeoutMs=$slow.ElapsedMs;Attempts=2;TimeoutClientSpans=$attempts.Count;
    ConnectionFailure=$disconnected.Body.reason;Recovered=$recovered.StatusCode;Open=$blocked.Body.reason;
    FirstProbe=$firstState;FinalState=(Get-BreakerState);CapacityRejected=$capacityRejected;
    CriticalExchange=$failed.StatusCode;SavedReplay=$replayed.StatusCode;TraceId=$slow.TraceId}
