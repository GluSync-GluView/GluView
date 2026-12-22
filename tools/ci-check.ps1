# Trava de publicacao: a Release so sai se o CI (.github/workflows/ci.yml) do commit estiver verde.
# Carregado por publish-release.ps1; testado por tools/tests/ci-check.tests.ps1.

# Decide a partir das execucoes do workflow (gh run list), da mais nova para a mais antiga. So a mais
# nova conta: rodar de novo um CI que falhou substitui o resultado anterior.
function Get-CiVerdict($runs) {
    $run = @($runs | Where-Object { $_ }) | Select-Object -First 1
    if (-not $run) {
        return @{ Verdict = "missing"; Message = "o CI ainda nao rodou neste commit: faca o push e espere o resultado" }
    }
    if ($run.status -ne "completed") {
        return @{ Verdict = "pending"; Message = "o CI deste commit ainda nao terminou: $($run.url)" }
    }
    if ($run.conclusion -eq "success") {
        return @{ Verdict = "ok"; Message = "CI verde neste commit" }
    }
    return @{ Verdict = "failed"; Message = "o CI deste commit terminou em '$($run.conclusion)': $($run.url)`n" +
        "      corrija e faca novo push ou, se a falha nao for do codigo, rode de novo: gh run rerun $($run.databaseId) --failed" }
}

# Execucoes do ci.yml na main para o commit. Erro de consulta vira excecao: sem resposta, nao publica.
function Get-CiRuns($gh, $repo, $sha) {
    $json = (& $gh run list --repo $repo --workflow ci.yml --branch main --commit $sha --limit 5 `
        --json databaseId,status,conclusion,url 2>$null) -join "`n"
    if ($LASTEXITCODE -ne 0) { throw "gh run list falhou (sem rede, ou token sem leitura de Actions?)" }
    # Sem @(...) em volta do ConvertFrom-Json: no PowerShell 5.1 a lista viraria um item so.
    $parsed = $json | ConvertFrom-Json
    return $parsed
}

# Consulta e, se o CI ainda nao terminou (ou nem comecou), espera ate $timeoutMinutes.
function Wait-CiVerdict([scriptblock]$fetch, [int]$timeoutMinutes, [int]$pollSeconds = 30) {
    $deadline = [DateTime]::UtcNow.AddMinutes($timeoutMinutes)
    $announced = $false
    while ($true) {
        try { $verdict = Get-CiVerdict (& $fetch) }
        catch { return @{ Verdict = "error"; Message = "nao consegui conferir o CI: $($_.Exception.Message)" } }
        if ($verdict.Verdict -notin "pending", "missing") { return $verdict }
        if ([DateTime]::UtcNow -ge $deadline) { return $verdict }
        if (-not $announced) {
            Write-Host "    esperando o CI terminar (ate $timeoutMinutes min)..." -ForegroundColor Yellow
            $announced = $true
        }
        Start-Sleep -Seconds $pollSeconds
    }
}
