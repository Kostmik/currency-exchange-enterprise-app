param([string]$GatewayUrl = 'http://localhost:8088')
$ErrorActionPreference = 'Stop'
$urls = @(
    "$GatewayUrl/livez", "$GatewayUrl/readyz",
    'http://localhost:8080/livez', 'http://localhost:8080/readyz',
    'http://localhost:8083/livez', 'http://localhost:8083/readyz',
    'http://localhost:9088/actuator/prometheus',
    'http://localhost:9080/actuator/prometheus',
    'http://localhost:9083/actuator/prometheus',
    'http://localhost:8081/livez', 'http://localhost:8081/readyz',
    'http://localhost:9081/actuator/prometheus',
    'http://localhost:9090/-/ready', 'http://localhost:9093/-/ready',
    'http://localhost:3100/ready', 'http://localhost:3200/ready',
    'http://localhost:3000/api/health'
)
foreach ($url in $urls) {
    $deadline = [datetime]::UtcNow.AddSeconds(35)
    do {
        $response = Invoke-WebRequest -Uri $url -TimeoutSec 10 -SkipHttpErrorCheck
        if ($response.StatusCode -ne 503 -or [datetime]::UtcNow -ge $deadline) { break }
        Start-Sleep -Seconds 2
    } while ($true)
    if ($response.StatusCode -ne 200) { throw "Не готов: $url, HTTP $($response.StatusCode)" }
    [pscustomobject]@{Url=$url; Status=[int]$response.StatusCode}
}
