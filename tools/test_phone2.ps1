$ErrorActionPreference = 'Continue'
$ADB = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$S = 'aff312be'
New-Item -ItemType Directory -Force test_shots | Out-Null
$script:Results = @()

function Log($ok, $name, $detail = '') {
    $line = "{0}  {1}  {2}" -f $(if ($ok) { 'PASS' } else { 'FAIL' }), $name, $detail
    $script:Results += $line
    Write-Host $line
}
function Get-Ui {
    & $ADB -s $S shell uiautomator dump /sdcard/ui.xml | Out-Null
    & $ADB -s $S pull /sdcard/ui.xml ui_test.xml 2>$null | Out-Null
    return [xml](Get-Content ui_test.xml -Raw -Encoding UTF8)
}
function Find-Id($xml, $part) { @($xml.SelectNodes('//node') | Where-Object { $_.'resource-id' -like "*$part*" }) }
function Find-Text($xml, $part) { @($xml.SelectNodes('//node') | Where-Object { $_.text -like "*$part*" }) }
function Center($node) {
    if ($node -and $node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        return @([int](([int]$Matches[1] + [int]$Matches[3]) / 2), [int](([int]$Matches[2] + [int]$Matches[4]) / 2))
    }
    return $null
}
function Tap-Node($node) {
    $c = Center $node
    if ($c) { & $ADB -s $S shell input tap $c[0] $c[1]; return $true }
    return $false
}
function Text-Id($xml, $part) {
    $n = Find-Id $xml $part | Select-Object -First 1
    if ($n) { return $n.text } else { return '' }
}
function Shot($name) {
    & $ADB -s $S shell screencap -p /sdcard/$name.png | Out-Null
    & $ADB -s $S pull /sdcard/$name.png "test_shots/$name.png" 2>$null | Out-Null
}
function Ensure-Main {
    $end = (Get-Date).AddSeconds(20)
    while ((Get-Date) -lt $end) {
        $xml = Get-Ui
        if ((Find-Id $xml 'btn_tab_home').Count -ge 1) { return $xml }
        & $ADB -s $S shell am start -n com.subq.enginex/.MainActivity | Out-Null
        Start-Sleep -Seconds 2
    }
    return Get-Ui
}
function Wait-UiText($idPart, $needle, $timeoutSec) {
    $end = (Get-Date).AddSeconds($timeoutSec)
    while ((Get-Date) -lt $end) {
        $xml = Get-Ui
        if ((Text-Id $xml $idPart) -like "*$needle*") { return $xml }
        Start-Sleep -Seconds 2
    }
    return Get-Ui
}
function MediaState {
    $lines = (& $ADB -s $S logcat -d -t 800) | Select-String 'com.subq.enginex' | Select-String 'playbackState=PlaybackState'
    if ($lines) {
        $last = $lines[-1].Line
        if ($last -match 'state=(PLAYING|PAUSED|BUFFERING|STOPPED|NONE)') { return $Matches[1] }
    }
    return 'NONE'
}

# ---------- подготовка: сид IPTV ----------
& $ADB -s $S shell am force-stop com.subq.enginex
$iptvJson = '[{"name":"ТестКанал1","group":"Тесты","url":"https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8","logo":""},{"name":"ТестКанал2","group":"Тесты","url":"https://bitmovin-a.akamaihd.net/content/sintel/hls/playlist.m3u8","logo":""},{"name":"ТестКанал3","group":"Тесты","url":"https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8","logo":""}]'
Set-Content -Path iptv_seed.json -Value $iptvJson -Encoding UTF8
& $ADB -s $S push iptv_seed.json /data/local/tmp/iptv_seed.json | Out-Null
& $ADB -s $S shell run-as com.subq.enginex cp /data/local/tmp/iptv_seed.json files/iptv_channels.json
$seedCheck = (& $ADB -s $S shell run-as com.subq.enginex cat files/iptv_channels.json) -join ''
Log ($seedCheck -like '*ТестКанал1*') 'SEED IPTV-кэш записан' "len=$($seedCheck.Length)"
& $ADB -s $S shell am start -n com.subq.enginex/.MainActivity | Out-Null
Start-Sleep -Seconds 5

# ---------- T1: Главная ----------
$xml = Ensure-Main
Log ((Text-Id $xml 'section_title') -eq 'Быстрый старт') 'T1 Главная' (Text-Id $xml 'section_title')
Shot 'u1_home'

# ---------- T2: карточка Радио Live играет станцию ----------
$card = Find-Text $xml 'Радио Live' | Select-Object -First 1
if ($card) { Tap-Node $card }
Start-Sleep -Seconds 6
$xml = Get-Ui
$now2 = Text-Id $xml 'tv_now'
Log ($now2 -ne '' -and $now2 -notlike '*Ничего не играет*' -and $now2 -notlike '*Остановлено*') 'T2 featured Радио Live играет' $now2
& $ADB -s $S shell input keyevent 127
Start-Sleep -Seconds 2

# ---------- T3: Радио-вкладка, список, медиасессия ----------
$xml = Ensure-Main
Tap-Node (Find-Id $xml 'btn_tab_radio' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Станций:' 30
$titles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($titles.Count -ge 5) 'T3 список станций' "count=$($titles.Count) status=$(Text-Id $xml 'status')"
$firstTitle = ''
if ($titles.Count -ge 1) {
    $firstTitle = $titles[0]
    Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
    $xml = Wait-UiText 'tv_now' $firstTitle 25
    Log ((Text-Id $xml 'tv_now') -like "*$firstTitle*") 'T3 станция играет' (Text-Id $xml 'tv_now')
    $st1 = MediaState
    Log (($st1 -eq 'PLAYING') -or ($st1 -eq 'BUFFERING')) 'T3 медиасессия не PAUSED' $st1
    & $ADB -s $S shell input keyevent 127
    Start-Sleep -Seconds 3
    $st2 = MediaState
    Log ($st2 -eq 'PAUSED') 'T3 медиа-пауза (127)' $st2
    & $ADB -s $S shell input keyevent 126
    Start-Sleep -Seconds 3
    $st3 = MediaState
    Log (($st3 -eq 'PLAYING') -or ($st3 -eq 'BUFFERING')) 'T3 медиа-play (126)' $st3
}
Shot 'u3_radio'

# ---------- T4: Медиатека музыка + NowPlaying (тап по названию в nowbar) ----------
$xml = Ensure-Main
Tap-Node (Find-Id $xml 'btn_tab_library' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Песен:' 20
$songTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($songTitles.Count -ge 1) 'T4 медиатека песни' "count=$($songTitles.Count)"
if ($songTitles.Count -ge 1) {
    $songTitle = $songTitles[0]
    Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
    $xml = Wait-UiText 'tv_now' $songTitle 15
    Log ((Text-Id $xml 'tv_now') -like "*$songTitle*") 'T4 песня играет' (Text-Id $xml 'tv_now')
    $nowNode = Find-Id $xml 'tv_now' | Select-Object -First 1
    Tap-Node $nowNode
    Start-Sleep -Seconds 3
    $xml = Get-Ui
    $isNp = (Find-Id $xml 'btn_tab_home').Count -eq 0
    Log $isNp 'T4 NowPlaying открылся (нет таб-бара)' ''
    Shot 'u4_nowplaying'
    & $ADB -s $S shell input keyevent 4
    Start-Sleep -Seconds 2
    $xml = Ensure-Main
    Log ((Find-Id $xml 'btn_tab_library').Count -ge 1) 'T4 back из NowPlaying -> Main' ''
}

# ---------- T5: Медиатека видео + фулскрин ----------
$xml = Ensure-Main
Tap-Node (Find-Id $xml 'btn_lib_video' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Видео:' 20
$vids = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($vids.Count -ge 1) 'T5 медиатека видео' "count=$($vids.Count) status=$(Text-Id $xml 'status')"
if ($vids.Count -ge 1) {
    Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
    $xml = Wait-UiText 'tv_now' $vids[0] 15
    Log ((Text-Id $xml 'tv_now') -like "*$($vids[0])*") 'T5 видео играет' (Text-Id $xml 'tv_now')
    & $ADB -s $S shell input tap 720 1200
    Start-Sleep -Seconds 3
    $xml = Get-Ui
    $rawUi = Get-Content ui_test.xml -Raw -Encoding UTF8
    Log (($rawUi -like '*КАЧЕСТВО*') -or ($rawUi -like '*PIP*')) 'T5 фулскрин по тапу' ''
    Shot 'u5_fullscreen'
    $close = Find-Text $xml '✕' | Select-Object -First 1
    if (-not (Tap-Node $close)) { & $ADB -s $S shell input tap 147 147 }
    Start-Sleep -Seconds 2
    $xml = Ensure-Main
    Log ((Find-Id $xml 'btn_tab_library').Count -ge 1) 'T5 выход из фулскрина' ''
}

# ---------- T6: IPTV ----------
$xml = Ensure-Main
Tap-Node (Find-Id $xml 'btn_tab_iptv' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Каналов: 3' 15
Log ((Text-Id $xml 'status') -like '*Каналов: 3*') 'T6 IPTV 3 канала' (Text-Id $xml 'status')
$chTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($chTitles.Count -ge 3) 'T6 список каналов' "count=$($chTitles.Count)"
if ($chTitles.Count -ge 2) {
    Tap-Node (Find-Id $xml 'tv_title')[1]
    $xml = Wait-UiText 'tv_now' 'ТестКанал2' 30
    Log ((Text-Id $xml 'tv_now') -like '*ТестКанал2*') 'T6 канал2 играет' (Text-Id $xml 'tv_now')
    Shot 'u6_iptv_play'
    & $ADB -s $S shell input tap 720 1200
    Start-Sleep -Seconds 3
    $xml = Get-Ui
    $chBtn = Find-Text $xml 'Каналы' | Where-Object { $_.'resource-id' -notlike '*section_title*' } | Select-Object -First 1
    if ($chBtn) {
        Tap-Node $chBtn
        Start-Sleep -Seconds 2
        $xml = Get-Ui
        $panelTitles = @(Find-Text $xml 'ТестКанал' | ForEach-Object { $_.text })
        Log ($panelTitles.Count -ge 2) 'T6 боковая панель' "panel=$($panelTitles -join ',')"
        Shot 'u6_side_panel'
        $target = Find-Text $xml 'ТестКанал3' | Select-Object -First 1
        if ($target) { Tap-Node $target }
        Start-Sleep -Seconds 6
        $xml = Get-Ui
        $rawUi = Get-Content ui_test.xml -Raw -Encoding UTF8
        Log ($rawUi -like '*ТестКанал3*') 'T6 переключил канал из панели' ''
        Shot 'u6_after_switch'
        $close = Find-Text $xml '✕' | Select-Object -First 1
        if (-not (Tap-Node $close)) { & $ADB -s $S shell input tap 147 147 }
        Start-Sleep -Seconds 2
    } else {
        Log $false 'T6 кнопка Каналы в фулскрине' 'не найдена'
    }
}

# ---------- T7: Rutube поиск ----------
$xml = Ensure-Main
Tap-Node (Find-Id $xml 'btn_tab_youtube' | Select-Object -First 1)
Start-Sleep -Seconds 2
$xml = Get-Ui
$edit = @($xml.SelectNodes('//node') | Where-Object { $_.class -eq 'android.widget.EditText' }) | Select-Object -First 1
if ($edit) {
    Tap-Node $edit
    Start-Sleep -Seconds 1
    & $ADB -s $S shell input text lofi
    Start-Sleep -Seconds 1
    $xml = Get-Ui
    $btn = @($xml.SelectNodes('//node') | Where-Object {
        $_.class -eq 'android.widget.Button' -and $_.clickable -eq 'true' -and
        $_.'resource-id' -notlike '*btn_tab*' -and $_.'resource-id' -notlike '*btn_lib*' -and
        $_.'resource-id' -notlike '*btn_prev*' -and $_.'resource-id' -notlike '*btn_next*' -and
        $_.'resource-id' -notlike '*btn_playpause*' -and $_.'resource-id' -notlike '*btn_stop*'
    }) | Select-Object -First 1
    if ($btn) { Tap-Node $btn } else { & $ADB -s $S shell input keyevent 66 }
    $xml = Wait-UiText 'status' 'Найдено:' 45
    $resTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
    Log ($resTitles.Count -ge 1) 'T7 Rutube поиск' "count=$($resTitles.Count) status=$(Text-Id $xml 'status')"
    Shot 'u7_search'
    if ($resTitles.Count -ge 1) {
        Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
        $xml = Wait-UiText 'tv_now' $resTitles[0] 35
        Log (((Text-Id $xml 'tv_now') -like "*$($resTitles[0])*")) 'T7 Rutube видео играет' (Text-Id $xml 'tv_now')
        Shot 'u7_play'
    }
} else {
    Log $false 'T7 поле поиска' 'EditText не найдено'
}

# ---------- T8: Избранное ----------
$xml = Ensure-Main
Tap-Node (Find-Id $xml 'btn_tab_radio' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Станций:' 25
$row = Find-Id $xml 'tv_title' | Select-Object -First 1
$favTitle = ''
if ($row) {
    $favTitle = $row.text
    $c = Center $row
    & $ADB -s $S shell input swipe $c[0] $c[1] $c[0] $c[1] 900
    Start-Sleep -Seconds 2
    $xml = Get-Ui
    Tap-Node (Find-Id $xml 'btn_tab_favs' | Select-Object -First 1)
    Start-Sleep -Seconds 2
    $xml = Get-Ui
    $favTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
    Log ($favTitle -ne '' -and (($favTitles -join ',') -like "*$favTitle*")) 'T8 избранное добавлено' "fav=$favTitle favs=$($favTitles -join ',')"
    Shot 'u8_favs'
    $row2 = Find-Id $xml 'tv_title' | Where-Object { $_.text -like "*$favTitle*" } | Select-Object -First 1
    if ($row2) {
        $c2 = Center $row2
        & $ADB -s $S shell input swipe $c2[0] $c2[1] $c2[0] $c2[1] 900
        Start-Sleep -Seconds 2
        $xml = Get-Ui
        $favTitles2 = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
        Log (($favTitles2 -join ',') -notlike "*$favTitle*") 'T8 избранное removed' "favs=$($favTitles2 -join ',')"
    }
} else {
    Log $false 'T8 строка станции' 'не найдена'
}

# ---------- T9/T10 финал ----------
$xml = Ensure-Main
Tap-Node (Find-Id $xml 'btn_tab_home' | Select-Object -First 1)
Start-Sleep -Seconds 2
Shot 'u9_home_final'
$log = (& $ADB -s $S logcat -d -t 6000) -join "`n"
$fatal = ([regex]::Matches($log, 'FATAL EXCEPTION')).Count
Log ($fatal -eq 0) 'T10 нет FATAL' "fatal=$fatal"
$script:Results | Set-Content -Path test_report2.txt -Encoding UTF8
Write-Host '--- summary ---'
Write-Host ($script:Results -join "`n")
