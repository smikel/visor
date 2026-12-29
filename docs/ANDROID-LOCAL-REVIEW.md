# Android on-phone AI review

Target: `smikel/visor`, branch `review/visor-local-ai`. The fork's `main` has not been changed. This is Android-native work, not a port of OpenVision’s iOS MLX binary. The original [Visor baseline](https://github.com/macedonga/visor/commit/8153f757d82b3ccc116d7f56eef4a3692006bf1b) is 47 commits beyond the previous fork main and already provides local LiteRT-LM image/text inference. We use its pinned Gemma 4 E2B model; no OpenAI subscription or API key is needed for local inference.

## What to try

- **Private typed question:** Settings → Meta AI → On this phone (the **Model** row with that provider, or **Without internet** with another provider) → download Gemma → **Ask privately on this phone**. Optionally select an already-imported still from the local Visor album. The photo is used only for that question. The question and answer are not written to the diary. See [the private entry and tests](PRIVATE-PHONE-QUESTION.md).
- **Glasses:** See [the hands-free settings and offline capabilities](on-phone-glasses.md). Selecting **On this phone** is different from automatic fallback when the internet drops. The model download alone does not install offline Android speech recognition or voices. This is still-photo Q&A, not continuous video analysis.
- **Diary:** Use search in the assistant history to filter voice notes, entries with photos, or explicitly marked offline fallback answers. Matches deep inside note transcripts show surrounding text. These are filters of existing records; they do not index the private question dialog.

## Windows / Android Studio

1. Keep your existing Visor installation and pairing. Use a spare compatible Android device, or update **only** an install of the same application ID signed by the same key. A CI debug APK does not have the upstream release signing key. Do not uninstall a paired release to get around `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. CI does not contain production app credentials: a fresh Meta setup will not work without the fork builder’s own authorized setup configuration.
2. In a new work folder, with JDK 21 on your PATH, Android SDK Platform 37 installed and `ANDROID_HOME` set, run:

   ```powershell
   git clone --single-branch --branch review/visor-local-ai https://github.com/smikel/visor.git visor-local-review
   git clone https://github.com/macedonga/visor-kit.git visor-kit
   git -C visor-kit switch --detach fb017f936c0a8a909ba169209882b16876f3fb52
   cd visor-local-review
   .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
   ```

3. The test APK is `app\build\outputs\apk\debug\app-debug.apk`. [Android review build runs](https://github.com/smikel/visor/actions/workflows/review-android.yml?query=branch%3Areview%2Fvisor-local-ai) publish the test APK and SHA-256 together **only after** the build and unit tests succeed. Open a successful run for the commit being reviewed, scroll to **Artifacts**, and unzip it. These are debug artifacts, not signed production releases or an update for an upstream installation.
4. On a device suitable for testing, download the model over Wi-Fi first (2.48 GB plus 0.50 GB spare space required; 64-bit, sufficient available memory). Disable Wi-Fi/mobile data, leave Bluetooth on. Ask about a distinctive detail of an imported still. Try the next question without choosing an image, remove the model and retry, then try the documented glasses flow with and without an installed offline voice. Do not submit a diary, transcript or personal photos with a test report. Report model readiness, stage, pass/fail, and approximate latency.

## What the evidence can and cannot tell you

The JVM tests exercise the production request/routing logic with a substitute for inference. They do not prove that a model generated an answer. The pinned real model was downloaded and its checksum verified; the actual Google 0.20.1 inference runtime could not initialize on the cloud host because its CPU-topology information was unavailable. That result says nothing about Pixel speed or accuracy. A successful CI build verifies compilation and unit tests only; it is not a paired-glasses test. Physical pairing, Android speech/voice availability, real generated text, recognition of a photo, and observed network traffic require a compatible actual handset. No device was modified.
