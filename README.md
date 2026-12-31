![UAI for Android. Your phone. Your AI.](hero.svg)

<p align="center">
  <a href="https://github.com/CerealNose/UAI-Android/releases/download/v0.2.0/UAI-Android-0.2.0.apk"><img alt="Download Android APK" src="https://img.shields.io/badge/Download_APK-v0.2.0-FF6032?style=for-the-badge"></a>
  <img alt="Android 8 or later, ARM64" src="https://img.shields.io/badge/Android_8+-ARM64-292929?style=for-the-badge">
  <img alt="13 models" src="https://img.shields.io/badge/Models-13-292929?style=for-the-badge">
</p>

**Run a language model on your Android phone.** Choose Normal or Uncensored, download a model once and chat offline. No account, API key, desktop or Ollama server is required.

<p align="center">
  <img src="discover.png" width="31%" alt="Choose Normal or Uncensored and see a hardware recommendation">
  <img src="models.png" width="31%" alt="Seven Uncensored choices ranked by memory fit">
  <img src="chat.png" width="31%" alt="A local conversation about a midnight haiku">
</p>

## Get started

1. Download the [signed preview APK](https://github.com/CerealNose/UAI-Android/releases/download/v0.2.0/UAI-Android-0.2.0.apk) on a 64-bit ARM phone running Android 8 or later. Open the file and follow Android’s installation prompts.
2. Pick **Normal** for original instruction models or **Uncensored** for community variants intended to refuse less often. Individual answers vary.
3. Tap **Choose model** to see the recommendation, task, download size and installation status. A different installed model stays available even if the recommendation changes.
4. Download on Wi-Fi and keep UAI open. The app checks the file against a pinned SHA-256 before loading it. If the connection drops, use Resume.
5. Start chatting. Tap the context menu for 2K, 4K or 8K. Use **New** to clear the selected conversation.

## What fits?

| Mode | Model families | Download per model |
| --- | --- | --- |
| Normal · 6 | Qwen2.5 Instruct, Qwen Coder, SmolLM2 | 398 MB–4.68 GB |
| Uncensored · 7 | Qwen2.5 Uncensored, Qwen Coder variants, Dolphin 3.0 | 398 MB–4.68 GB |

Tap **Your hardware** for the chip, graphics renderer when available, CPU cores, available RAM and storage. UAI reserves half of physical RAM for the system and conversation. It recommends the largest general Qwen2.5 model that fits the other half, has space on disk and leaves at least 650 MB of currently available memory. If none qualifies, the app says so. This is a fit estimate. Android can reclaim memory at any time.

The app runs text inference on up to four CPU threads. GPU detection is informational. Conversations are held in memory, separately for each model. Closing the app can clear them. Long chats may require a larger context or a fresh conversation. This preview does not include camera input, image recognition, cloud sync or automatic device benchmarks.

## Tested on a phone

On one Android 16 device with 7.2 GiB of RAM, the 1.5B Normal model generated a short haiku at **10.5 tokens/s**. The 1.5B Uncensored model generated short creative replies at **10.3–11.7 tokens/s**. These are individual generation readings after the first token, not full response times. Prompt length, temperature of the phone and background apps affect performance. The other catalog entries have verified file links but have not all been run on a phone.

## Privacy and model files

The app requests internet access for model downloads. Hugging Face and its file delivery providers receive download requests. Prompts and generated replies are processed on the phone. The APK contains no model weights. Model files remain in app storage until removed or uninstalled.

[models.json](models.json) records the publisher, pinned revision, filename, size and checksum of every model. Each model has its own license and terms. Review its model card before use. For example, see [Normal 1.5B](https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF) and [Uncensored 1.5B](https://huggingface.co/mradermacher/Qwen2.5-1.5B-Instruct-uncensored-GGUF).

For an offline transfer, put the exact file in the app’s external files directory under Android/data/ai.uai.mobile/files. Use normal.gguf for catalog index 0, uncensored.gguf for index 1, and modelN.gguf for higher zero-based indices. Select the model again and tap Import. After verification, you can delete the staged copy.

## Build on Windows

Use PowerShell 7, JDK 17, CMake 3.31 and Ninja. Set JAVA_HOME and ANDROID_HOME. Install Android SDK platform 35, build tools 35.0.0 and NDK 27.2.12479018. Put CMake and Ninja on PATH. Use a short checkout path.

~~~powershell
./build.ps1
~~~

The script checks the pinned source and library hashes, builds the ARM64 library, packages the app and verifies the signature. Build output and a local signing key live under build/. Keep the key and password private and backed up. A locally signed APK cannot update an installation signed by a different key.

The design grew from [all-uncensored-ai](https://github.com/51bodila/all-uncensored-ai). Android inference uses [llama.cpp b5046](https://github.com/ggml-org/llama.cpp/tree/b5046) ([MIT notice](LLAMA-LICENSE.txt)). Networking uses Square’s OkHttp and Okio ([Apache 2.0](APACHE-2.0.txt)).
