# Requires PowerShell 7, JDK 17, CMake and Ninja on PATH.
$ErrorActionPreference='Stop'
$source=$PSScriptRoot
if(!$env:ANDROID_HOME -or !$env:JAVA_HOME){throw "Set ANDROID_HOME and JAVA_HOME first."}
$java="$env:JAVA_HOME/bin"
$tools="$env:ANDROID_HOME/build-tools/35.0.0"
$ndk="$env:ANDROID_HOME/ndk/27.2.12479018"
$jar="$env:ANDROID_HOME/platforms/android-35/android.jar"
$llvm="$ndk/toolchains/llvm/prebuilt/windows-x86_64/bin"
function Get-Dependency($url,$file,$sha){
    if(!(Test-Path $file)){Invoke-WebRequest -Uri $url -OutFile $file}
    if((Get-FileHash $file).Hash -ne $sha){throw "Integrity check failed for $file"}
}
function Assert-Exit {if($LASTEXITCODE -ne 0){throw "Tool failed: $LASTEXITCODE"}}
New-Item -ItemType Directory -Force "$source/build" | Out-Null
Push-Location "$source/build"
try {
Get-Dependency 'https://codeload.github.com/ggml-org/llama.cpp/zip/refs/tags/b5046' llama.zip '628626865CDC521BCFCBD3F11DD1CA8A229E13899132847138814E88D060EBF6'
Get-Dependency 'https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp/3.14.9/okhttp-3.14.9.jar' okhttp.jar '2570FAB55515CBF881D7A4CEEF49FC515490BC027057E666776A2832465AECA0'
Get-Dependency 'https://repo.maven.apache.org/maven2/com/squareup/okio/okio/1.17.5/okio-1.17.5.jar' okio.jar '19A7FF48D86D3CF4497F7F250FBF295F430C13A528DD5B7B203F821802B886AD'
if(!(Test-Path llama.cpp-b5046)){tar.exe -xf llama.zip; Assert-Exit}
cmake -S $source -B native -G Ninja "-DLLAMA_DIR=$PWD/llama.cpp-b5046" "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON
Assert-Exit
cmake --build native --target uai -j 3
Assert-Exit
foreach($folder in 'res/drawable','assets','lib/arm64-v8a','classes','dex'){New-Item -ItemType Directory -Path $folder -Force|Out-Null}

Copy-Item "$source/icon.xml" res/drawable
Copy-Item "$source/mobile.html","$source/LLAMA-LICENSE.txt","$source/APACHE-2.0.txt","$source/models.json" assets
& "$llvm/llvm-strip.exe" --strip-unneeded -o lib/arm64-v8a/libuai.so native/libuai.so
Assert-Exit
& "$java/javac.exe" -source 8 -target 8 -encoding UTF-8 -classpath "okhttp.jar;okio.jar" -bootclasspath "$jar;$tools/core-lambda-stubs.jar" -d classes "$source/Main.java"
Assert-Exit
& "$java/jar.exe" cf classes.jar -C classes .
Assert-Exit
& "$java/java.exe" -cp "$tools/lib/d8.jar" com.android.tools.r8.D8 --release --lib $jar --min-api 26 --output dex classes.jar okhttp.jar okio.jar
Assert-Exit
& "$tools/aapt.exe" package -f -M "$source/AndroidManifest.xml" -I $jar -S res -A assets -F raw.apk
Assert-Exit
& "$java/jar.exe" uf raw.apk -C dex classes.dex lib/arm64-v8a/libuai.so
Assert-Exit
& "$tools/zipalign.exe" -f -P 16 4 raw.apk aligned.apk
Assert-Exit
if(!(Test-Path uai.p12)){
 $bytes=New-Object byte[] 32
 [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
 [Convert]::ToBase64String($bytes)|Set-Content key.pass -Encoding ascii
 & "$java/keytool.exe" -genkeypair -storetype PKCS12 -keystore uai.p12 -storepass:file key.pass -alias uai -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=UAI Android Preview"
 Assert-Exit
}
$apk="$PWD/UAI-Android-0.2.0.apk"
& "$java/java.exe" -jar "$tools/lib/apksigner.jar" sign --ks uai.p12 --ks-pass file:key.pass --v4-signing-enabled false --out $apk aligned.apk
Assert-Exit
& "$java/java.exe" -jar "$tools/lib/apksigner.jar" verify --verbose $apk
Assert-Exit


} finally { Pop-Location }
