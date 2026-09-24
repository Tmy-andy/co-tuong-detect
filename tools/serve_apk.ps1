# Serve tools/dist (index.html + APK) for phones on the same Wi-Fi; prints the URL
$ip = (Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.*" } | Select-Object -First 1).IPAddress
Write-Host "Mở trên điện thoại (cùng Wi-Fi): http://${ip}:8000/"
& "$PSScriptRoot\..\.venv\Scripts\python.exe" "$PSScriptRoot\serve_apk.py" 8000
