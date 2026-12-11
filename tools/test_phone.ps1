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
    if ($node.bounds -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        return @([int](([int]$Matches[1] + [int]$Matches[3]) / 2), [int](([int]$Matches[2] + [int]$Matches[4]) / 2))
    }
    return $null
}
function Tap-Node($node) {
    $c = Center $node
    if ($c) { & $ADB -s $S shell input tap $c[0] $c[1] }
}
function Text-Id($xml, $part) {
    $n = Find-Id $xml $part | Select-Object -First 1
    if ($n) { return $n.text } else { return '' }
}
function Shot($name) {
    & $ADB -s $S shell screencap -p /sdcard/$name.png | Out-Null
    & $ADB -s $S pull /sdcard/$name.png "test_shots/$name.png" 2>$null | Out-Null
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
    $out = (& $ADB -s $S shell dumpsys media_session) -join "`n"
    if ($out -match 'state=PLAYING') { return 'PLAYING' }
    if ($out -match 'state=PAUSED') { return 'PAUSED' }
    if ($out -match 'state=STOPPED') { return 'STOPPED' }
    return 'NONE'
}

# ---------- подготовка: сид IPTV-кэша (3 тестовых канала) ----------
& $ADB -s $S shell am force-stop com.subq.enginex
$iptvJson = '[{"name":"ТестКанал1","group":"Тесты","url":"https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8","logo":""},{"name":"ТестКанал2","group":"Тесты","url":"https://bitmovin-a.akamaihd.net/content/sintel/hls/playlist.m3u8","logo":""},{"name":"ТестКанал3","group":"Тесты","url":"https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8","logo":""}]'
Set-Content -Path iptv_seed.json -Value $iptvJson -Encoding UTF8
& $ADB -s $S push iptv_seed.json /data/local/tmp/iptv_seed.json | Out-Null
& $ADB -s $S shell run-as com.subq.enginex cp /data/local/tmp/iptv_seed.json files/iptv_channels.json
& $ADB -s $S shell am start -n com.subq.enginex/.MainActivity | Out-Null
Start-Sleep -Seconds 5

# ---------- T1: Главная ----------
$xml = Get-Ui
$st = Text-Id $xml 'section_title'
Log ($st -eq 'Быстрый старт') 'T1 Главная: заголовок' $st
Log ((Find-Id $xml 'btn_tab_home').Count -ge 1) 'T1 таб-бар на месте' ''
Shot 't1_home'

# ---------- T2: featured-карточка Радио Live -> режим Радио ----------
$card = Find-Text $xml 'Радио Live' | Select-Object -First 1
if ($card) { Tap-Node $card }
Start-Sleep -Seconds 3
$xml = Wait-UiText 'section_title' 'Станции' 10
Log ((Text-Id $xml 'section_title') -eq 'Станции') 'T2 featured -> Радио' (Text-Id $xml 'section_title')

# ---------- T3: список станций + тап -> играет + медиасессия ----------
$xml = Wait-UiText 'status' 'Станций:' 25
$titles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($titles.Count -ge 5) 'T3 список станций загружен' "count=$($titles.Count)"
$firstTitle = $titles[0]
Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
$xml = Wait-UiText 'tv_now' $firstTitle 20
Log (((Text-Id $xml 'tv_now') -like "*$firstTitle*") -or ((Text-Id $xml 'status') -like "*$firstTitle*")) 'T3 тап по станции -> играет' (Text-Id $xml 'tv_now')
Start-Sleep -Seconds 2
Log ((MediaState) -eq 'PLAYING') 'T3 медиасессия PLAYING' (MediaState)
& $ADB -s $S shell input keyevent 127
Start-Sleep -Seconds 2
Log ((MediaState) -eq 'PAUSED') 'T3 медиа-клавиша пауза (127)' (MediaState)
& $ADB -s $S shell input keyevent 126
Start-Sleep -Seconds 2
Log ((MediaState) -eq 'PLAYING') 'T3 медиа-клавиша play (126)' (MediaState)
Shot 't3_radio'

# ---------- T4: Медиатека музыка + NowPlaying ----------
$xml = Get-Ui
Tap-Node (Find-Id $xml 'btn_tab_library' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Песен:' 20
$songTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($songTitles.Count -ge 1) 'T4 медиатека: песни' "count=$($songTitles.Count) status=$(Text-Id $xml 'status')"
$songTitle = $songTitles[0]
Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
$xml = Wait-UiText 'tv_now' $songTitle 15
Log ((Text-Id $xml 'tv_now') -like "*$songTitle*") 'T4 локальная песня играет' (Text-Id $xml 'tv_now')
Tap-Node (Find-Id $xml 'row_nowplay' | Select-Object -First 1)
Start-Sleep -Seconds 3
$xml = Get-Ui
$rawUi = Get-Content ui_test.xml -Raw -Encoding UTF8
Log ($rawUi -like "*$songTitle*") 'T4 NowPlaying открылся' ''
Shot 't4_nowplaying'
& $ADB -s $S shell input keyevent 4
Start-Sleep -Seconds 2

# ---------- T5: Медиатека видео + фулскрин ----------
$xml = Get-Ui
Tap-Node (Find-Id $xml 'btn_lib_video' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Видео:' 20
$vids = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($vids.Count -ge 1) 'T5 медиатека: видео' "count=$($vids.Count) status=$(Text-Id $xml 'status')"
if ($vids.Count -ge 1) {
    Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
    Start-Sleep -Seconds 5
    $xml = Get-Ui
    Log ((Text-Id $xml 'tv_now') -like "*$($vids[0])*") 'T5 видео играет встроенно' (Text-Id $xml 'tv_now')
    & $ADB -s $S shell input tap 720 1200
    Start-Sleep -Seconds 3
    $xml = Get-Ui
    $rawUi = Get-Content ui_test.xml -Raw -Encoding UTF8
    Log (($rawUi -like '*КАЧЕСТВО*') -or ($rawUi -like '*PIP*')) 'T5 фулскрин по тапу видео' ''
    Shot 't5_fullscreen'
    $close = Find-Text $xml '✕' | Select-Object -First 1
    if ($close) { Tap-Node $close } else { & $ADB -s $S shell input tap 147 147 }
    Start-Sleep -Seconds 2
    $xml = Get-Ui
    Log ((Find-Id $xml 'btn_tab_library').Count -ge 1) 'T5 выход из фулскрина (✕)' ''
}

# ---------- T6: IPTV: 3 канала, тап, фулскрин, боковая панель ----------
$xml = Get-Ui
Tap-Node (Find-Id $xml 'btn_tab_iptv' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Каналов: 3' 15
Log ((Text-Id $xml 'status') -like '*Каналов: 3*') 'T6 IPTV-кэш: 3 канала' (Text-Id $xml 'status')
$chTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log ($chTitles.Count -ge 3) 'T6 список каналов' "count=$($chTitles.Count)"
if ($chTitles.Count -ge 2) {
    Tap-Node (Find-Id $xml 'tv_title')[1]
    $xml = Wait-UiText 'tv_now' 'ТестКанал2' 25
    Log ((Text-Id $xml 'tv_now') -like '*ТестКанал2*') 'T6 тап по каналу 2 -> играет' (Text-Id $xml 'tv_now')
    Shot 't6_iptv_play'
    & $ADB -s $S shell input tap 720 1200
    Start-Sleep -Seconds 3
    $xml = Get-Ui
    $rawUi = Get-Content ui_test.xml -Raw -Encoding UTF8
    Log (($rawUi -like '*КАЧЕСТВО*') -or ($rawUi -like '*PIP*')) 'T6 IPTV фулскрин' ''
    $chBtn = Find-Text $xml 'Каналы' | Where-Object { $_.'resource-id' -notlike '*section_title*' } | Select-Object -First 1
    if ($chBtn) {
        Tap-Node $chBtn
        Start-Sleep -Seconds 2
        $xml = Get-Ui
        $panelTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
        if ($panelTitles.Count -eq 0) { $panelTitles = @(Find-Text $xml 'ТестКанал' | ForEach-Object { $_.text }) }
        Log ($panelTitles.Count -ge 2) 'T6 боковая панель каналов' "panel=$($panelTitles -join ',')"
        Shot 't6_side_panel'
        $target = Find-Text $xml 'ТестКанал3' | Select-Object -First 1
        if ($target) { Tap-Node $target }
        Start-Sleep -Seconds 6
        $xml = Get-Ui
        $rawUi = Get-Content ui_test.xml -Raw -Encoding UTF8
        Log ($rawUi -like '*ТестКанал3*') 'T6 переключение канала из панели' ''
        Shot 't6_after_switch'
        $close = Find-Text $xml '✕' | Select-Object -First 1
        if ($close) { Tap-Node $close } else { & $ADB -s $S shell input tap 147 147 }
        Start-Sleep -Seconds 2
    } else {
        Log $false 'T6 кнопка Каналы в фулскрине' 'не найдена'
    }
}

# ---------- T7: Rutube-поиск ----------
$xml = Get-Ui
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
    $xml = Wait-UiText 'status' 'Найдено:' 40
    $resTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
    Log ($resTitles.Count -ge 1) 'T7 Rutube поиск lofi' "count=$($resTitles.Count) status=$(Text-Id $xml 'status')"
    Shot 't7_search'
    if ($resTitles.Count -ge 1) {
        Tap-Node (Find-Id $xml 'tv_title' | Select-Object -First 1)
        $xml = Wait-UiText 'tv_now' $resTitles[0] 30
        Log (((Text-Id $xml 'tv_now') -like "*$($resTitles[0])*") -or ((Text-Id $xml 'status') -like '*Играет*')) 'T7 Rutube-видео играет' (Text-Id $xml 'tv_now')
        Shot 't7_play'
    }
} else {
    Log $false 'T7 поле поиска' 'EditText не найдено'
}

# ---------- T8: Избранное (лонгпресс) ----------
$xml = Get-Ui
Tap-Node (Find-Id $xml 'btn_tab_radio' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Станций:' 20
$row = Find-Id $xml 'tv_title' | Select-Object -First 1
$favTitle = $row.text
$c = Center $row
& $ADB -s $S shell input swipe $c[0] $c[1] $c[0] $c[1] 900
Start-Sleep -Seconds 2
$xml = Get-Ui
Tap-Node (Find-Id $xml 'btn_tab_favs' | Select-Object -First 1)
$xml = Wait-UiText 'status' 'Избранное' 10
Start-Sleep -Seconds 1
$xml = Get-Ui
$favTitles = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
Log (($favTitles -join ',') -like "*$favTitle*") 'T8 лонгпресс -> избранное' "favs=$($favTitles -join ',')"
Shot 't8_favs'
$row = Find-Id $xml 'tv_title' | Where-Object { $_.text -like "*$favTitle*" } | Select-Object -First 1
if ($row) {
    $c = Center $row
    & $ADB -s $S shell input swipe $c[0] $c[1] $c[0] $c[1] 900
    Start-Sleep -Seconds 2
    $xml = Get-Ui
    $favTitles2 = @(Find-Id $xml 'tv_title' | ForEach-Object { $_.text } | Where-Object { $_ })
    Log (($favTitles2 -join ',') -notlike "*$favTitle*") 'T8 повторный лонгпресс -> удалено' "favs=$($favTitles2 -join ',')"
}

# ---------- T9: Главная снова + финальный скрин ----------
$xml = Get-Ui
Tap-Node (Find-Id $xml 'btn_tab_home' | Select-Object -First 1)
Start-Sleep -Seconds 2
Shot 't9_home_final'

# ---------- T10: краш-скан ----------
$log = (& $ADB -s $S logcat -d -t 4000) -join "`n"
$fatal = ([regex]::Matches($log, 'FATAL EXCEPTION')).Count
Log ($fatal -eq 0) 'T10 нет FATAL в logcat' "fatal=$fatal"
$pidNow = (& $ADB -s $S shell pidof com.subq.enginex)
Log (($pidNow -join '') -ne '') 'T10 процесс жив' "pid=$pidNow"

$script:Results | Set-Content -Path test_report.txt -Encoding UTF8
Write-Host '--- summary ---'
Write-Host ($script:Results -join "`n")
