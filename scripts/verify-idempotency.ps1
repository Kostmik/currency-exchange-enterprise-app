param(
    [string]$GatewayUrl = 'http://localhost:8088',
    [guid]$Key,
    [ValidateSet('USD','EUR','RUB','GBP')][string]$FromCurrency = 'USD',
    [ValidateSet('USD','EUR','RUB','GBP')][string]$ToCurrency = 'EUR',
    [decimal]$Amount = 100
)
$ErrorActionPreference = 'Stop'
$session = & "$PSScriptRoot/open-course-session.ps1" -GatewayUrl $GatewayUrl
$csrf = Invoke-RestMethod -UseBasicParsing -WebSession $session "$GatewayUrl/bff/csrf"
$body = @{fromCurrency=$FromCurrency;toCurrency=$ToCurrency;amount=$Amount} | ConvertTo-Json
function Send-Exchange([string]$Json, [string]$Key, [bool]$IncludeCsrf = $true) {
    $headers = @{}
    if ($Key) { $headers['Idempotency-Key']=$Key }
    if ($IncludeCsrf) { $headers[$csrf.headerName]=$csrf.token }
    try {
        Invoke-WebRequest -UseBasicParsing -WebSession $session -Method Post -Uri "$GatewayUrl/api/exchanges" `
            -ContentType 'application/json' -Headers $headers -Body $Json
    } catch {
        $response = $_.Exception.Response
        if ($null -eq $response) { throw }
        [pscustomobject]@{StatusCode=[int]$response.StatusCode;Headers=$response.Headers}
    } finally {
        $null = $session.Headers.Remove('Idempotency-Key')
        $null = $session.Headers.Remove($csrf.headerName)
    }
}
if ($PSBoundParameters.ContainsKey('Key')) {
    $response = Send-Exchange $body ($Key.ToString())
    if ($response.StatusCode -eq 201) {
        throw 'Получен HTTP 201: для этого пользователя ключ ещё не использовался, поэтому создан новый обмен.'
    }
    if ($response.StatusCode -ne 200) {
        throw "Ожидался HTTP 200, получен $($response.StatusCode). Проверьте ключ, валюты и сумму исходного обмена."
    }
    if ((@($response.Headers['Idempotency-Replayed']) -join ',') -ne 'true') { throw 'Повтор не распознан.' }
    $exchange = $response.Content | ConvertFrom-Json
    [pscustomobject]@{Status='OK';HttpStatus=200;ExchangeId=$exchange.exchangeId;Key=$Key;Replayed=$true}
    return
}

$key = [guid]::NewGuid().ToString()
$first = Send-Exchange $body $key
$repeat = Send-Exchange $body $key
if ($first.StatusCode -ne 201 -or $repeat.StatusCode -ne 200) { throw 'Первый обмен должен вернуть 201, повтор — 200.' }
if ((@($repeat.Headers['Idempotency-Replayed']) -join ',') -ne 'true') { throw 'Повтор не распознан.' }
$a = $first.Content | ConvertFrom-Json
$b = $repeat.Content | ConvertFrom-Json
if ($a.exchangeId -ne $b.exchangeId -or $a.exchangedAmount -ne $b.exchangedAmount) { throw 'Повтор изменил результат обмена.' }
$different = @{fromCurrency=$FromCurrency;toCurrency=$ToCurrency;amount=($Amount + 1)} | ConvertTo-Json
if ((Send-Exchange $different $key).StatusCode -ne 422) { throw 'Изменённое тело должно дать 422.' }
if ((Send-Exchange $body '').StatusCode -ne 400) { throw 'Отсутствующий ключ должен дать 400.' }
if ((Send-Exchange $body 'bad-key').StatusCode -ne 400) { throw 'Некорректный ключ должен дать 400.' }
if ((Send-Exchange $body $key $false).StatusCode -ne 403) { throw 'Ключ не должен обходить CSRF.' }
[pscustomobject]@{Status='OK';ExchangeId=$a.exchangeId;Key=$key;Replayed=$true;Mismatch=422;MissingKey=400;Csrf=403}
