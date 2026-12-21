param(
    [Parameter(Mandatory=$true)][string]$OutputDirectory,
    # 保留旧仓库下载路径以兼容 v0.1.143 及更早版本应用内 OTA（GitHub 自动 301 跳转至 hbq0405/osm-tv）；
    # 存量电视全部升级到新版后，可改为 'hbq0405/osm-tv'。
    [string]$ApkUrlRepo = 'hbq0405/etkn-tv'
)
$ErrorActionPreference='Stop'
$repo=Split-Path $PSScriptRoot -Parent
$signingProps = if($env:OSM_TV_SIGNING_PROPERTIES){$env:OSM_TV_SIGNING_PROPERTIES}else{$env:ETKN_TV_SIGNING_PROPERTIES}
if(-not $signingProps -or -not (Test-Path -LiteralPath $signingProps)){throw 'Set OSM_TV_SIGNING_PROPERTIES (or legacy ETKN_TV_SIGNING_PROPERTIES) to your existing private signing properties file.'}
if(-not $env:ANDROID_HOME){throw 'Set ANDROID_HOME to your Android SDK.'}
Push-Location $repo
try {
    & .\gradlew.bat :app:assembleRelease :app:lintRelease :app:testReleaseUnitTest --console=plain
    if($LASTEXITCODE -ne 0){throw 'Release checks failed.'}
    $tools=Get-ChildItem -LiteralPath (Join-Path $env:ANDROID_HOME 'build-tools') -Directory | Sort-Object Name -Descending | Select-Object -First 1
    $apk=Join-Path $repo 'app/build/outputs/apk/release/app-release.apk'
    & (Join-Path $tools.FullName 'apksigner.bat') verify --verbose --print-certs $apk
    if($LASTEXITCODE -ne 0){throw 'APK signature verification failed.'}
    $config=Get-Content -LiteralPath (Join-Path $repo 'app/build.gradle') -Raw
    $version=[regex]::Match($config,"versionName '([^']+)'").Groups[1].Value
    $code=[int][regex]::Match($config,'versionCode (\d+)').Groups[1].Value
    if(-not $version -or $code -lt 1){throw 'Missing release version.'}
    $out=New-Item -ItemType Directory -Path $OutputDirectory -Force
    $name="osm-tv-$version.apk"
    Copy-Item -LiteralPath $apk -Destination (Join-Path $out.FullName $name)
    $hash=(Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    $manifest=[ordered]@{packageName='xyz.etkn.tv';versionCode=$code;versionName=$version;size=(Get-Item -LiteralPath $apk).Length;apkUrl="https://github.com/$ApkUrlRepo/releases/download/v$version/$name";sha256=$hash;releaseNotes="OSM TV $version"}
    $updatePath=Join-Path $out.FullName 'update.json'
    [System.IO.File]::WriteAllText($updatePath, ($manifest | ConvertTo-Json) + "`n", $utf8NoBom)
    $manifestHash=(Get-FileHash -LiteralPath $updatePath -Algorithm SHA256).Hash.ToLowerInvariant()
    [System.IO.File]::WriteAllText((Join-Path $out.FullName 'SHA256SUMS.txt'), "$hash  $name`n$manifestHash  update.json`n", $utf8NoBom)
    Write-Output "Verified release assets saved to $($out.FullName). Review release notes before publishing."
} finally {Pop-Location}
