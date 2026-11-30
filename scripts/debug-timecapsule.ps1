# Runs the standalone GTNH Advent Calendar debug (no Spring/DB): fetches random message windows, has the AI
# evaluate them and prints every decision along the way. Nothing is posted to Discord.
#
# Usage:
#   .\scripts\debug-timecapsule.ps1 -ChannelId 791510841446236181 -Year 2021
#   .\scripts\debug-timecapsule.ps1 -ChannelId 791510841446236181 -NoAi          # fetch only, no AI cost
#   .\scripts\debug-timecapsule.ps1 -ChannelId "791510841446236181,1522585815740321914" -Year 2026   # several channels
#   .\scripts\debug-timecapsule.ps1 -ChannelId 791510841446236181 -Seed 42 -ShowRaw   # repeatable, full detail
#   .\scripts\debug-timecapsule.ps1 -Inspect 1522585815740321914   # describe a channel (or list a server's channels), no AI
[CmdletBinding(DefaultParameterSetName = 'Run')]
param(
    # Channels to draw windows from, comma separated. Defaults to #gtnh and #actually-gtnh (and never #general).
    # A channel that didn't exist in the chosen year is skipped, so this is right for every year: only #gtnh
    # before 2026-07, both from then on.
    [Parameter(ParameterSetName = 'Run')][string]$ChannelId = '791510841446236181,1522585815740321914',
    # Inspect mode: give a channel ID (describes it) or a server ID (lists its text channels). Shows when each was
    # created, whether Griddy can read it, and the dates of its first/latest message. Prints no message content.
    [Parameter(Mandatory = $true, ParameterSetName = 'Inspect')][string]$Inspect,
    [int]$Year = 0,
    # December day 1-31, mapped to a year of history: 1 = 2020, 2-5 = 2021, 6-9 = 2022, 10-13 = 2023, 14-17 = 2024,
    # 18-23 = 2025, 24-31 = 2026. -Year wins if both are given.
    [int]$Day = 0,
    [int]$Attempts = 3,
    # 0 = automatic: 3 windows per attempt, or 4 when two or more channels are in range (2026).
    [int]$Windows = 0,
    [double]$Threshold = 7,
    # Added to the score when 3+ different people are in the chosen moment (0 turns it off).
    [double]$MultiBonus = 1.0,
    # 'anthropic' is the default purely because the developer running this has Anthropic API credits
    # (needs ANTHROPIC_API_KEY in .env). 'openrouter' needs OPENROUTER_API_KEY instead.
    [ValidateSet('anthropic', 'openrouter')][string]$Backend = 'anthropic',
    [string]$Model = '',
    [long]$Seed = 0,
    [switch]$NoAi,
    [switch]$ShowRaw,
    [switch]$RejectFlagged,
    # Remember the winning moment (in .timecapsule/used-moments.tsv, gitignored) so later runs never pick it again.
    # Without this, runs read the memory but never write to it, so tuning runs don't block good moments.
    [switch]$Record
)
$root = Split-Path $PSScriptRoot -Parent
$envFile = Join-Path $root '.env'
if (-not (Test-Path $envFile)) { Write-Error ".env not found. Copy .env.template to .env and fill it in."; exit 1 }

Get-Content $envFile | ForEach-Object {
    $line = $_.Trim()
    if ($line -eq '' -or $line.StartsWith('#')) { return }
    $name, $value = $line -split '=', 2
    [Environment]::SetEnvironmentVariable($name.Trim(), $value.Trim(), 'Process')
}
if ($env:BOT_TOKEN -like 'INSERT_*') { Write-Error "BOT_TOKEN in .env is still the placeholder."; exit 1 }

Set-Location $root
$cpFile = Join-Path $root 'target\debug-classpath.txt'
.\mvnw.cmd -q compile dependency:build-classpath "-Dmdep.outputFile=$cpFile"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$cp = "target\classes;" + (Get-Content $cpFile -Raw).Trim()

if ($PSCmdlet.ParameterSetName -eq 'Inspect') {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
    java "-Dstdout.encoding=UTF-8" -cp $cp com.dylansbogar.griddybot.debug.GuildInspectDebug $Inspect
    exit $LASTEXITCODE
}
$javaArgs = @($ChannelId, '--backend', $Backend, '--attempts', $Attempts, '--threshold', $Threshold, '--multi-bonus', $MultiBonus)
if ($Year -ne 0) { $javaArgs += @('--year', $Year) }
if ($Day -ne 0) { $javaArgs += @('--day', $Day) }
if ($Windows -ne 0) { $javaArgs += @('--windows', $Windows) }
if ($Model -ne '') { $javaArgs += @('--model', $Model) }
if ($Seed -ne 0) { $javaArgs += @('--seed', $Seed) }
if ($NoAi) { $javaArgs += '--no-ai' }
if ($ShowRaw) { $javaArgs += '--show-raw' }
if ($RejectFlagged) { $javaArgs += '--reject-flagged' }
if ($Record) { $javaArgs += '--record' }
# UTF-8 end to end so emoji and curly apostrophes in messages print properly instead of as "?".
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
java "-Dstdout.encoding=UTF-8" -cp $cp com.dylansbogar.griddybot.debug.TimeCapsuleDebug @javaArgs
