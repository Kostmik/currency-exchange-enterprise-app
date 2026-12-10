param(
    [string]$GatewayUrl = 'http://localhost:8088',
    [Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [guid]$Key = [guid]::NewGuid()
)
$ErrorActionPreference = 'Stop'
if (-not $Session) { $Session = & "$PSScriptRoot/open-course-session.ps1" -GatewayUrl $GatewayUrl }
$csrf = Invoke-RestMethod -WebSession $Session "$GatewayUrl/bff/csrf"
$headers = @{$csrf.headerName=$csrf.token; 'Idempotency-Key'=$Key.ToString()}
try {
    $reply = Invoke-WebRequest -Method Post -WebSession $Session "$GatewayUrl/api/exchanges" `
        -Headers $headers -ContentType 'application/json' `
        -Body '{"fromCurrency":"USD","toCurrency":"EUR","amount":100.00}' -SkipHttpErrorCheck
    $content = if ($reply.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($reply.Content) } else { $reply.Content }
    [pscustomobject]@{StatusCode=[int]$reply.StatusCode; Key=$Key; Body=($content | ConvertFrom-Json)}
} finally {
    $null = $Session.Headers.Remove('Idempotency-Key')
    $null = $Session.Headers.Remove($csrf.headerName)
}

