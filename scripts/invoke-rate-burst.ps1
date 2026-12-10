param(
    [string]$GatewayUrl='http://localhost:8088',
    [Microsoft.PowerShell.Commands.WebRequestSession]$Session,
    [ValidateRange(1,40)][int]$Count=20
)
$ErrorActionPreference='Stop'
if (-not $Session) { $Session = & "$PSScriptRoot/open-course-session.ps1" -GatewayUrl $GatewayUrl }
$handler = [Net.Http.HttpClientHandler]::new()
$handler.CookieContainer = $Session.Cookies
$handler.MaxConnectionsPerServer = $Count + 1
$client = [Net.Http.HttpClient]::new($handler)
$client.Timeout = [TimeSpan]::FromSeconds(8)
$tasks = [Collections.Generic.List[System.Threading.Tasks.Task[Net.Http.HttpResponseMessage]]]::new()
$requests = [Collections.Generic.List[Net.Http.HttpRequestMessage]]::new()
try {
    for ($i=0; $i -lt $Count; $i++) {
        $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get, "$GatewayUrl/api/rates/USD")
        $null = $request.Headers.TryAddWithoutValidation('X-Request-ID',[guid]::NewGuid().ToString())
        $requests.Add($request)
        $tasks.Add($client.SendAsync($request))
    }
    # Этот маршрут не зависит от рекомендаций и проверяется во время нагрузки.
    $independent = $client.GetAsync("$GatewayUrl/bff/me").GetAwaiter().GetResult()
    try {
        if ([int]$independent.StatusCode -ne 200) { throw 'Независимый маршрут шлюза недоступен.' }
    } finally { $independent.Dispose() }
    foreach ($task in $tasks) {
        $response = $task.GetAwaiter().GetResult()
        try {
            $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
            [pscustomobject]@{StatusCode=[int]$response.StatusCode;Degraded=$body.degraded;Reason=$body.reason}
        } finally { $response.Dispose() }
    }
} finally {
    $client.CancelPendingRequests()
    foreach ($request in $requests) { $request.Dispose() }
    $client.Dispose()
}
