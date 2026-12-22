# Testes da trava de CI (tools/ci-check.ps1), sem rede e sem Pester:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\tests\ci-check.tests.ps1
$ErrorActionPreference = "Stop"
. (Join-Path (Split-Path -Parent $PSScriptRoot) "ci-check.ps1")
$script:failures = 0
function Check($name, $actual, $expected) {
    if ($actual -eq $expected) { Write-Host "ok    $name" }
    else { Write-Host "FALHA $name : esperado '$expected', veio '$actual'" -ForegroundColor Red; $script:failures++ }
}
function Run($status, $conclusion) { [pscustomobject]@{ databaseId = 1; status = $status; conclusion = $conclusion; url = "https://exemplo" } }

Check "verde libera" (Get-CiVerdict @(Run "completed" "success")).Verdict "ok"
Check "vermelho barra" (Get-CiVerdict @(Run "completed" "failure")).Verdict "failed"
Check "cancelado barra" (Get-CiVerdict @(Run "completed" "cancelled")).Verdict "failed"
Check "rodando espera" (Get-CiVerdict @(Run "in_progress" "")).Verdict "pending"
Check "na fila espera" (Get-CiVerdict @(Run "queued" "")).Verdict "pending"
Check "sem execucao nao libera" (Get-CiVerdict @()).Verdict "missing"
Check "nulo nao libera" (Get-CiVerdict $null).Verdict "missing"
Check "vale a mais nova: verde depois de vermelho" (Get-CiVerdict @((Run "completed" "success"), (Run "completed" "failure"))).Verdict "ok"
Check "vale a mais nova: vermelho depois de verde" (Get-CiVerdict @((Run "completed" "failure"), (Run "completed" "success"))).Verdict "failed"

Check "erro de consulta nao libera" (Wait-CiVerdict { throw "sem rede" } 0 0).Verdict "error"
Check "tempo esgotado nao libera" (Wait-CiVerdict { Run "in_progress" "" } 0 0).Verdict "pending"
$script:calls = 0
$waited = Wait-CiVerdict { $script:calls++; if ($script:calls -lt 3) { Run "in_progress" "" } else { Run "completed" "success" } } 1 0
Check "espera ate ficar verde" $waited.Verdict "ok"
Check "consultou tres vezes" $script:calls 3

if ($script:failures) { Write-Host "$script:failures falha(s)" -ForegroundColor Red; exit 1 }
Write-Host "tudo certo"
