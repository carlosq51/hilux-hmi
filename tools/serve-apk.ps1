# Sirve el APK por WiFi para instalarlo desde el navegador del radio.
# Uso: powershell -ExecutionPolicy Bypass -File tools\serve-apk.ps1
# Para la app del celular:  -Module phone
param([int]$Port = 8000, [string]$Module = 'app')

$apk = Join-Path $PSScriptRoot "..\$Module\build\outputs\apk\debug\$Module-debug.apk" | Resolve-Path
$title = if ($Module -eq 'phone') { 'HILUX LINK' } else { 'HILUX HMI' }
$ips = Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notmatch '^(127\.|169\.254\.)' } | Select-Object -ExpandProperty IPAddress

$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Any, $Port)
$listener.Start()
Write-Host "Sirviendo $apk"
foreach ($ip in $ips) { Write-Host "  En el navegador del radio abre:  http://${ip}:$Port" }
Write-Host "Ctrl+C para detener."

$page = @"
<html><head><meta name="viewport" content="width=device-width"><meta charset="utf-8"></head>
<body style="background:#05070a;color:#e8edf2;font-family:sans-serif;text-align:center;padding-top:80px">
<h1 style="letter-spacing:12px;font-weight:300">$title</h1>
<a href="/hilux-hmi.apk" style="display:inline-block;margin-top:30px;padding:24px 48px;background:#e23b3b;color:white;border-radius:16px;font-size:28px;text-decoration:none">Descargar e instalar</a>
</body></html>
"@

while ($true) {
    $client = $listener.AcceptTcpClient()
    try {
        $stream = $client.GetStream()
        $reader = [System.IO.StreamReader]::new($stream)
        $request = $reader.ReadLine()
        while (($line = $reader.ReadLine()) -ne '' -and $null -ne $line) { }
        Write-Host "$(Get-Date -Format HH:mm:ss) $($client.Client.RemoteEndPoint) $request"
        if ($request -match '^GET /hilux-hmi\.apk') {
            $bytes = [System.IO.File]::ReadAllBytes($apk)
            $header = "HTTP/1.1 200 OK`r`nContent-Type: application/vnd.android.package-archive`r`nContent-Disposition: attachment; filename=hilux-hmi.apk`r`nContent-Length: $($bytes.Length)`r`nConnection: close`r`n`r`n"
        } else {
            $bytes = [System.Text.Encoding]::UTF8.GetBytes($page)
            $header = "HTTP/1.1 200 OK`r`nContent-Type: text/html; charset=utf-8`r`nContent-Length: $($bytes.Length)`r`nConnection: close`r`n`r`n"
        }
        $h = [System.Text.Encoding]::ASCII.GetBytes($header)
        $stream.Write($h, 0, $h.Length)
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush()
    } catch {
        Write-Host "Error: $_"
    } finally {
        $client.Close()
    }
}
