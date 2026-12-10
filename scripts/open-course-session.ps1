param([string]$GatewayUrl = 'http://localhost:8088')
$ErrorActionPreference = 'Stop'
if (([uri]$GatewayUrl).Host -ne 'localhost' -or ([uri]$GatewayUrl).Scheme -ne 'http') {
    throw 'Помощник предназначен только для локального HTTP localhost.'
}
$browser = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
$page = Invoke-WebRequest -UseBasicParsing -WebSession $browser -Uri "$GatewayUrl/oauth2/authorization/keycloak"
$action = [Net.WebUtility]::HtmlDecode([regex]::Match($page.Content,
    '<form id="kc-form-login"[^>]*action="([^"]+)"').Groups[1].Value)
if (-not $action) { throw 'Не найдена форма Keycloak; проверьте готовность realm.' }
if (([uri]$action).Host -ne 'localhost' -or ([uri]$action).Scheme -ne 'http') {
    throw 'Форма Keycloak должна оставаться в локальном HTTP-контуре.'
}
# Только для HTTP localhost: Keycloak помечает часть cookies Secure.
$cookieHeaders = @($page.Headers['Set-Cookie']) -join ','
$loginCookies = ($cookieHeaders -split ',\s*(?=[^=;,\s]+=)' | ForEach-Object { ($_ -split ';', 2)[0].Trim() }) -join '; '
if ($PSVersionTable.PSVersion.Major -eq 5) {
    # HttpWebRequest fills the Cookie header from the session's CookieContainer.
    # Reuse the response cookies on the same local login action over HTTP.
    foreach ($pair in ($loginCookies -split '; ')) {
        if ($pair -notmatch '^([^=]+)=(.*)$') { continue }
        $cookie = New-Object System.Net.Cookie -ArgumentList $Matches[1], $Matches[2], '/realms/course/login-actions'
        $browser.Cookies.Add([uri]$action, $cookie)
    }
    $null = Invoke-WebRequest -UseBasicParsing -WebSession $browser -Method Post -Uri $action `
        -ContentType 'application/x-www-form-urlencoded' -Body @{username='editor';password='editor'}
} else {
    try {
        $null = Invoke-WebRequest -UseBasicParsing -WebSession $browser -Method Post -Uri $action `
            -Headers @{Cookie=$loginCookies} -ContentType 'application/x-www-form-urlencoded' `
            -Body @{username='editor';password='editor'}
    } finally {
        $null = $browser.Headers.Remove('Cookie')
    }
}
$me = Invoke-RestMethod -UseBasicParsing -WebSession $browser -Uri "$GatewayUrl/bff/me"
if ($me.name -ne 'editor') { throw 'Вход редактора не завершился.' }
$browser
