param(
    [string]$GatewayUrl = 'http://localhost:8088',
    [Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [ValidatePattern('^[A-Za-z]{3}$')][string]$CurrencyCode = 'USD'
)
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSVersion.Major -lt 7) { throw 'Нужен PowerShell 7.' }
if (-not $Session) { $Session = & "$PSScriptRoot/open-course-session.ps1" -GatewayUrl $GatewayUrl }
$requestId = [guid]::NewGuid().ToString()
$traceId = [guid]::NewGuid().ToString('N')
$watch = [Diagnostics.Stopwatch]::StartNew()
try {
    $response = Invoke-WebRequest -WebSession $Session -Uri "$GatewayUrl/api/rates/$CurrencyCode" `
        -Headers @{'X-Request-ID'=$requestId;traceparent="00-$traceId-00f067aa0ba902b7-01"} -SkipHttpErrorCheck
    $watch.Stop()
    $content = if ($response.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($response.Content) } else { $response.Content }
    [pscustomobject]@{StatusCode=[int]$response.StatusCode;ElapsedMs=$watch.ElapsedMilliseconds;
        RequestId=$requestId;TraceId=$traceId;CurrencyCode=$CurrencyCode;Body=($content | ConvertFrom-Json)}
} finally {
    $null = $Session.Headers.Remove('X-Request-ID')
    $null = $Session.Headers.Remove('traceparent')
}
