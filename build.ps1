$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$tools='deps/sdk/build-tools/35.0.0'
$jar='deps/sdk/platforms/android-35/android.jar'
$bin='deps/java/bin'
function RunChecked([string]$program,[string[]]$params){
    & $program @params
    if($LASTEXITCODE -ne 0){throw "$program failed: $LASTEXITCODE"}
}
New-Item -ItemType Directory -Force build/classes,build/dex,dist|Out-Null
RunChecked "$tools/aapt2.exe" @('compile','--dir','res','-o','build/resources.zip')
RunChecked "$tools/aapt2.exe" @('link','--custom-package','ink.purview','-A','assets','--manifest','AndroidManifest.xml','-I',$jar,'--java','build','-o','build/base.apk','build/resources.zip')
$classDir=Join-Path $PSScriptRoot 'build/classes/ink/purview'
if(Test-Path -LiteralPath $classDir){Get-ChildItem -LiteralPath $classDir -File -Filter '*.class' | ForEach-Object {Remove-Item -LiteralPath $_.FullName}}
$src=@(Get-ChildItem src/ink/purview/*.java|ForEach-Object FullName)
RunChecked "$bin/javac.exe" (@('-encoding','UTF-8','-source','8','-target','8','-bootclasspath',"$jar;$tools/core-lambda-stubs.jar",'-d','build/classes','build/ink/purview/R.java')+$src)
RunChecked "$bin/jar.exe" @('cf','build/code.jar','-C','build/classes','.')
RunChecked "$bin/java.exe" @('-cp',"$tools/lib/d8.jar",'com.android.tools.r8.D8','--release','--min-api','26','--lib',$jar,'--output','build/dex','build/code.jar')
RunChecked "$bin/jar.exe" @('uf','build/base.apk','-C','build/dex','classes.dex')
RunChecked "$tools/zipalign.exe" @('-f','4','build/base.apk','build/aligned.apk')
$dir=Join-Path $env:LOCALAPPDATA 'PureRefLookSigning'
New-Item -ItemType Directory -Force $dir|Out-Null
$key=Join-Path $dir 'PureRefLook.p12'
$secret=Join-Path $dir 'sign.dpapi'
if(!(Test-Path $secret)){
    if(Test-Path $key){throw 'Signing password unavailable'}
    ConvertFrom-SecureString (ConvertTo-SecureString ([Guid]::NewGuid().ToString('N')) -AsPlainText -Force)|Set-Content $secret
}
$env:PUR_SIGN=(New-Object System.Net.NetworkCredential('',(ConvertTo-SecureString (Get-Content $secret -Raw).Trim()))).Password
try{
    if(!(Test-Path $key)){
        RunChecked "$bin/keytool.exe" @('-genkeypair','-alias','purview','-keyalg','RSA','-keysize','3072','-validity','10000','-dname','CN=PureRef Look','-keystore',$key,'-storetype','PKCS12','-storepass:env','PUR_SIGN')
    }
    RunChecked "$bin/java.exe" @('-jar',"$tools/lib/apksigner.jar",'sign','--ks',$key,'--ks-pass','env:PUR_SIGN','--v4-signing-enabled','false','--out','dist/PureRefLook.apk','build/aligned.apk')
}finally{Remove-Item Env:PUR_SIGN -ErrorAction SilentlyContinue}
RunChecked "$bin/java.exe" @('-jar',"$tools/lib/apksigner.jar",'verify','--verbose','dist/PureRefLook.apk')
