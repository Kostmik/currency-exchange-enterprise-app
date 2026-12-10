function Invoke-CourseSql {
    param([ValidateSet('exchange','audit')][string]$Database, [string]$Sql)
    $service = if ($Database -eq 'exchange') { 'postgres' } else { 'audit-postgres' }
    $userName = if ($Database -eq 'exchange') { if ($env:DB_USER) { $env:DB_USER } else { 'course' } } else { 'audit' }
    $output = & docker compose exec -T $service psql -v ON_ERROR_STOP=1 -U $userName -d $Database -t -A -c $Sql
    if ($LASTEXITCODE -ne 0) { throw "Не выполнен SQL в $Database" }
    return ($output -join [Environment]::NewLine).Trim()
}
function Get-CourseEvent {
    param([guid]$ExchangeId)
    $raw = Invoke-CourseSql exchange "select row_to_json(e) from (select id, payload, published_at, attempt_count, next_attempt_at from outbox_events where payload::jsonb->'data'->>'exchangeId'='$ExchangeId' order by occurred_at desc limit 1) e;"
    if (-not $raw) { throw 'Не найдена outbox-запись обмена' }
    return $raw | ConvertFrom-Json
}
function Get-CourseAuditCount {
    param([guid]$EventId)
    return [int](Invoke-CourseSql audit "select count(*) from audit_entries where id='$EventId';")
}
function Wait-CourseDelivery {
    param([guid]$ExchangeId)
    $deadline = [datetime]::UtcNow.AddSeconds(70)
    do {
        $event = Get-CourseEvent $ExchangeId
        if ($event.published_at -and (Get-CourseAuditCount $event.id) -eq 1) { return $event }
        Start-Sleep -Milliseconds 500
    } while ([datetime]::UtcNow -lt $deadline)
    throw 'Публикация и аудит не завершились за 70 секунд. Проверьте брокер, binding, relay и обработчик.'
}
function Get-CourseRabbitHeaders {
    return @{Authorization='Basic '+[Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes('course:course-dev-only'))}
}
function Send-CourseEvent {
    param([string]$Payload)
    $body = @{properties=@{content_type='application/json';delivery_mode=2};routing_key='exchange.completed.v1';
        payload=$Payload;payload_encoding='string'} | ConvertTo-Json -Depth 8
    $result = Invoke-RestMethod -Method Post -Headers (Get-CourseRabbitHeaders) -ContentType 'application/json' `
        -Body ([Text.Encoding]::UTF8.GetBytes($body)) 'http://localhost:15672/api/exchanges/%2F/currency.domain.v1/publish'
    if (-not $result.routed) { throw 'Сообщение не маршрутизировано. Проверьте очередь и binding.' }
}
function Get-CourseDuplicateCount {
    $metrics = (Invoke-WebRequest http://localhost:9081/actuator/prometheus).Content
    $match = [regex]::Match($metrics, '(?m)^exchange_audit_events_total\{result="duplicate"\}\s+([0-9.eE+-]+)')
    if (-not $match.Success) { return 0.0 }
    return [double]::Parse($match.Groups[1].Value,[Globalization.CultureInfo]::InvariantCulture)
}
