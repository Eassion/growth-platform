param([string]$Base = 'http://127.0.0.1:8080', [switch]$Coupon)
$ErrorActionPreference = 'Stop'
$user = 'demo-' + [guid]::NewGuid().ToString('N')
$activity = if ($Coupon) { 2 } else { 1 }
$url = "$Base/activities/$activity/users/$user"
function Wait-GrowthBalance([scriptblock]$Condition) {
    for ($i=0; $i -lt 60; $i++) {
        $state = Invoke-RestMethod -Uri $url
        $wallet = Invoke-RestMethod -Uri "$Base/users/$user/wallet"
        $state | Add-Member -NotePropertyName points -NotePropertyValue $wallet.points
        if (& $Condition $state) { return $state }
        Start-Sleep -Milliseconds 250
    }
    throw "Balance timeout for $user"
}
Invoke-RestMethod -Method Post -Uri "$Base/users/$user/checkin"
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
if ($Coupon) {
    $second = Invoke-RestMethod -Method Post -Uri "$url/draw" -Headers @{'Idempotency-Key'='draw-2'}
    $third = Invoke-RestMethod -Method Post -Uri "$url/draw" -Headers @{'Idempotency-Key'='draw-3'}
    if ($first.prize -ne 201 -or $second.prize -ne 201 -or $third.prize -ne 202) {
        throw 'Expected two fallback credits followed by the unlocked coupon. Check stock.'
    }
    for ($i=0; $i -lt 60; $i++) {
        $award = Invoke-RestMethod -Uri "$url/awards/$($third.orderId)"
        if ($award.status -eq 'ISSUED') { break }
        Start-Sleep -Milliseconds 250
    }
    if ($award.type -ne 'COUPON' -or $award.status -ne 'ISSUED' -or $award.value -ne 1001) {
        throw 'Coupon missing'
    }
    $award | ConvertTo-Json
    Wait-GrowthBalance {param($s) $s.used -eq 3 -and $s.tickets -eq 0 -and $s.points -eq 12}
}
"PASS $user"
