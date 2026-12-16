param([string]$Base = 'http://127.0.0.1:8080')
$ErrorActionPreference = 'Stop'
$user = 'demo-' + [guid]::NewGuid().ToString('N')
$url = "$Base/activities/1/users/$user"
function Wait-GrowthBalance([scriptblock]$Condition) {
    for ($i=0; $i -lt 60; $i++) {
        $state = Invoke-RestMethod -Uri $url
        if (& $Condition $state) { return $state }
        Start-Sleep -Milliseconds 250
    }
    throw "Balance timeout for $user"
}
Invoke-RestMethod -Method Post -Uri "$url/checkin"
Wait-GrowthBalance {param($s) $s.points -eq 20}
$exchange = @{ 'Idempotency-Key' = 'buy-1' }
Invoke-RestMethod -Method Post -Uri "$url/exchange" -Headers $exchange
Invoke-RestMethod -Method Post -Uri "$url/exchange" -Headers $exchange
Wait-GrowthBalance {param($s) $s.tickets -eq 3 -and $s.points -eq 10}
$draw = @{ 'Idempotency-Key' = 'draw-1' }
$first = Invoke-RestMethod -Method Post -Uri "$url/draw" -Headers $draw
$again = Invoke-RestMethod -Method Post -Uri "$url/draw" -Headers $draw
if ($first.orderId -ne $again.orderId -or $first.prize -ne $again.prize) {throw 'Replay mismatch'}
$first | ConvertTo-Json
$balance = Wait-GrowthBalance {param($s) $s.used -eq 1 -and $s.completed -eq 1 -and $s.tickets -eq 2 -and $s.points -gt 10}
$balance | ConvertTo-Json
"PASS $user"
