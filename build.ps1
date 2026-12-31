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
Get-Dependency 'https://codeload.github.com/ggml-org/llama.cpp/zip/refs/tags/b6500' llama6500.zip '0EF1B128945DB9E0EFA587F4E4C2AE45FEE09C47DC3C4BE06469B5148AC43207'
Get-Dependency 'https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp/3.14.9/okhttp-3.14.9.jar' okhttp.jar '2570FAB55515CBF881D7A4CEEF49FC515490BC027057E666776A2832465AECA0'
Get-Dependency 'https://repo.maven.apache.org/maven2/com/squareup/okio/okio/1.17.5/okio-1.17.5.jar' okio.jar '19A7FF48D86D3CF4497F7F250FBF295F430C13A528DD5B7B203F821802B886AD'
if(!(Test-Path llama.cpp-b6500)){tar.exe -xf llama6500.zip; Assert-Exit}
Get-Dependency 'https://codeload.github.com/KhronosGroup/Vulkan-Headers/zip/refs/tags/v1.4.321' headers.zip 'CACE1D5832FC00287C9B10B27577C41033B2C86434E884EEF5C8DCEA098D5118'
if(!(Test-Path Vulkan-Headers-1.4.321)){tar.exe -xf headers.zip; Assert-Exit}
$vkPath="llama.cpp-b6500/ggml/src/ggml-vulkan/ggml-vulkan.cpp"
$sourceVk=Get-Content $vkPath -Raw
if(!$sourceVk.Contains("Pipeline unavailable: ")){
    $sourceVk=$sourceVk.Replace('subctx->s->buffer.bindPipeline(', 'if(!pipeline->pipeline) throw std::runtime_error("Pipeline unavailable: " + pipeline->name); subctx->s->buffer.bindPipeline(')
    $sourceVk=$sourceVk.Replace('const bool use_subgroups = device->subgroup_arithmetic', 'const bool use_subgroups = device->vendor_id != 0x5143 && device->subgroup_arithmetic')
    $sourceVk=$sourceVk.Replace('device->subgroup_size_control = device->subgroup_size_control &&','device->subgroup_size_control = device->vendor_id != 0x5143 && device->subgroup_size_control &&')
    $sourceVk=$sourceVk.Replace('} else if ((dst->ne[1] == 1 || (dst->ne[1] <= mul_mat_vec_max_cols','} else if (ctx->device->vendor_id != 0x5143 && (dst->ne[1] == 1 || (dst->ne[1] <= mul_mat_vec_max_cols')
    Set-Content $vkPath $sourceVk -Encoding utf8
}
cmake -S $source -B native -G Ninja "-DLLAMA_DIR=$PWD/llama.cpp-b6500" "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 "-DVulkan_GLSLC_EXECUTABLE=$ndk/shader-tools/windows-x86_64/glslc.exe" "-DVULKAN_HEADERS=$PWD/Vulkan-Headers-1.4.321" -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON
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
& "$java/java.exe" -cp "$tools/lib/d8.jar" com.android.tools.r8.D8 --release --lib $jar --min-api 28 --output dex classes.jar okhttp.jar okio.jar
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
$apk="$PWD/UAI-Android-0.3.0.apk"
& "$java/java.exe" -jar "$tools/lib/apksigner.jar" sign --ks uai.p12 --ks-pass file:key.pass --v4-signing-enabled false --out $apk aligned.apk
Assert-Exit
& "$java/java.exe" -jar "$tools/lib/apksigner.jar" verify --verbose $apk
Assert-Exit


} finally { Pop-Location }



