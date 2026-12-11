$ErrorActionPreference = 'Continue'
$ADB = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$S = 'aff312be'
function Get-Ui {
    for ($i = 0; $i -lt 4; $i++) {
        Remove-Item ui_test.xml -ErrorAction SilentlyContinue
        $out = & $ADB -s $S shell uiautomator dump /sdcard/ui.xml 2>&1
        if ((Test-Path ui_test.xml) -eq $false) { & $ADB -s $S pull /sdcard/ui.xml ui_test.xml 2>$null | Out-Null }
        if (Test-Path ui_test.xml) {
            try { return [xml](Get-Content ui_test.xml -Raw -Encoding UTF8) } catch { }
        }
        Start-Sleep -Seconds 2
    }
    return $null
}
function Find-Id($xml, $part) { @($xml.SelectNodes('//node') | Where-Object { $_.'resource-id' -like "*$part*" }) }
function Text-Id($xml, $part) {
    $n = Find-Id $xml $part | Select-Object -First 1
    if ($n) { return $n.text } else { return '' }
}
function Center($node) {
    if ($node -and $node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        return @([int](([int]$Matches[1] + [int]$Matches[3]) / 2), [int](([int]$Matches[2] + [int]$Matches[4]) / 2))
    }
    return $null
}

& $ADB -s $S shell am force-stop com.subq.enginex
& $ADB -s $S shell am start -n com.subq.enginex/.MainActivity | Out-Null
Write-Host 'жду 30с загрузки каталога...'
Start-Sleep -Seconds 30
$xml = Get-Ui
if ($xml) {
    $tab = Find-Id $xml 'btn_tab_radio' | Select-Object -First 1
    $c = Center $tab
    & $ADB -s $S shell input tap $c[0] $c[1]
    Start-Sleep -Seconds 4
}
$xml = Get-Ui
$status = Text-Id $xml 'status'
$titles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Write-Host "STATUS: $status"
Write-Host "TITLES_VISIBLE: $($titles.Count) first=$($titles[0])"
if ($status -match 'Станций: (\d+)') { Write-Host "COUNT_FROM_STATUS: $($Matches[1])" }
& $ADB -s $S shell screencap -p /sdcard/radio_check.png | Out-Null
& $ADB -s $S pull /sdcard/radio_check.png radio_check.png 2>$null | Out-Null
Write-Host 'logcat radio-browser ошибки:'
& $ADB -s $S logcat -d -t 1000 2>&1 | Select-String -Pattern 'radio|EngineX|UnknownHost|SSL|timeout' | Select-Object -Last 8 | ForEach-Object { $_.Line }
