# Sends the viewing history file Netflix lets you download to your What's On server.
#   On netflix.com: Account > your profile > Viewing activity > Download all
#   .\import-netflix.ps1 -Csv C:\path\NetflixViewingActivity.csv -Server http://your-server:8787
# The file has two columns, Title and Date. Change -Culture if your dates are not day/month/year.
param([Parameter(Mandatory)][string]$Csv, [Parameter(Mandatory)][string]$Server, [string]$Culture = 'en-AU')
$ErrorActionPreference = 'Stop'
$fmt = [Globalization.CultureInfo]::GetCultureInfo($Culture)
$rows = Import-Csv -LiteralPath $Csv -Encoding UTF8 |
  ForEach-Object { [pscustomobject]@{ Title = $_.Title; When = [datetime]::Parse($_.Date, $fmt).Date.AddHours(12) } } |
  Sort-Object When -Descending

$items = [ordered]@{}   # one entry per title, newest first
foreach ($r in $rows) {
  $t = $r.Title
  $ts = [DateTimeOffset]::new($r.When).ToUnixTimeMilliseconds()
  # "Show: Season 4: Episode name" is a series; anything else is taken as a film
  if ($t -match '^(.+?): (?:Season|Series|Part|Volume|Chapter|Book) (\d+): (.+)$') { $name = $Matches[1]; $season = [int]$Matches[2]; $ep = $Matches[3] }
  elseif ($t -match '^(.+?): (?:Limited Series|Collection|Special)s?: (.+)$') { $name = $Matches[1]; $season = 1; $ep = $Matches[2] }
  else { $name = $t; $season = 0; $ep = '' }
  $ep = $ep.Trim('"')
  $key = $name.ToLowerInvariant()
  if (-not $items.Contains($key)) {
    $items[$key] = @{ title = $name; tv = ($season -gt 0); season = $season; ts = $ts; epTitles = New-Object System.Collections.ArrayList }
  }
  # the server works out the episode number from the names watched in the newest season
  if ($ep -and $items[$key].season -eq $season) { [void]$items[$key].epTitles.Add($ep) }
}

$all = @($items.Values)
$added = 0; $updated = 0; $unmatched = @()
for ($i = 0; $i -lt $all.Count; $i += 50) {
  $chunk = @($all[$i..([Math]::Min($i + 49, $all.Count - 1))])
  $body = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -Depth 5 -InputObject @{ source = 'netflix'; items = $chunk }))
  $out = Invoke-RestMethod -Method Post -Uri ($Server.TrimEnd('/') + '/api/ingest') -ContentType 'application/json' -Body $body -TimeoutSec 600
  $added += $out.added; $updated += $out.updated; $unmatched += $out.unmatched
}
"$($all.Count) titles read: $added added, $updated updated, $($unmatched.Count) not matched."
if ($unmatched.Count) { 'Not matched: ' + (($unmatched | Select-Object -First 20) -join '; ') }
"The newest 500 are kept. Open What's On on the TV to pick them up."
