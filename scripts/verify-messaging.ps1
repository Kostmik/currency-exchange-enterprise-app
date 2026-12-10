param(
    [string]$GatewayUrl='http://localhost:8088',
    [ValidatePattern('^currency-exchange-lab08(?:-[a-z0-9][a-z0-9-]*)?$')]
    [string]$ExpectedProjectName='currency-exchange-lab08'
)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/messaging-functions.ps1"
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    $configuration = (& docker compose config --format json | ConvertFrom-Json)
    if ($LASTEXITCODE -ne 0 -or $configuration.name -ne $ExpectedProjectName) {
        throw 'Проверка предназначена только для собственного стенда обмена валют.'
    }
    $session = & "$PSScriptRoot/open-course-session.ps1" -GatewayUrl $GatewayUrl
    $normal = & "$PSScriptRoot/send-demo-exchange.ps1" -GatewayUrl $GatewayUrl -Session $session
    if ($normal.StatusCode -ne 201) { throw "Первый обмен вернул HTTP $($normal.StatusCode)." }
    $first = Wait-CourseDelivery $normal.Body.exchangeId
    try {
        & docker compose stop rabbitmq | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Не удалось остановить учебный брокер' }
        $offline = & "$PSScriptRoot/send-demo-exchange.ps1" -GatewayUrl $GatewayUrl -Session $session
        if ($offline.StatusCode -ne 201) { throw "Обмен без RabbitMQ вернул HTTP $($offline.StatusCode)." }
        $pending = Get-CourseEvent $offline.Body.exchangeId
        if ($pending.published_at) { throw 'Во время остановки брокера ожидалась pending-запись' }
    } finally {
        & docker compose start rabbitmq | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Не удалось восстановить учебный брокер' }
    }
    $recovered = Wait-CourseDelivery $offline.Body.exchangeId
    if ($recovered.id -ne $pending.id) { throw 'После восстановления найден другой eventId.' }
    $duplicatesBefore = Get-CourseDuplicateCount
    Send-CourseEvent $recovered.payload
    Send-CourseEvent $recovered.payload
    $deadline = [datetime]::UtcNow.AddSeconds(20)
    while ((Get-CourseDuplicateCount) -lt ($duplicatesBefore+2) -and [datetime]::UtcNow -lt $deadline) {
        Start-Sleep -Milliseconds 500
    }
    if ((Get-CourseDuplicateCount) -lt ($duplicatesBefore+2) -or (Get-CourseAuditCount $recovered.id) -ne 1) {
        throw 'Повторы не подтверждены или дали более одного эффекта'
    }
    $queueUrl = 'http://localhost:15672/api/queues/%2F/currency.audit.dlq.v1'
    $before = [int](Invoke-RestMethod $queueUrl -Headers (Get-CourseRabbitHeaders)).messages_ready
    Send-CourseEvent '{"invalid":true}'
    $deadline = [datetime]::UtcNow.AddSeconds(25)
    do {
        Start-Sleep -Seconds 1
        $after = [int](Invoke-RestMethod $queueUrl -Headers (Get-CourseRabbitHeaders)).messages_ready
    } while ($after -le $before -and [datetime]::UtcNow -lt $deadline)
    if ($after -le $before) { throw 'Некорректное сообщение не обнаружено в DLQ' }
    [pscustomobject]@{Status='OK';NormalEvent=$first.id;RecoveredEvent=$recovered.id;OutageExchange=$offline.Body.exchangeId;
        AuditRows=(Get-CourseAuditCount $recovered.id);DuplicatesObserved=2;DlqIncrease=($after-$before)}
} finally { Pop-Location }
