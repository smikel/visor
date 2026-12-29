# Android on-phone AI review

Target: `smikel/visor`. New code is integrated on `review/visor-local-ai`, built and reviewed there, then advanced to `main` when verified. The fork's main already includes the checked v4.3.0 local-AI baseline. Use the reviewed commit listed with each test APK; the review branch can be ahead of main. This is Android-native work, not a port of OpenVision’s iOS MLX binary. The original [Visor baseline](https://github.com/macedonga/visor/commit/8153f757d82b3ccc116d7f56eef4a3692006bf1b) is 47 commits beyond the previous fork main and already provides local LiteRT-LM image/text inference. We use its pinned Gemma 4 E2B model; no OpenAI subscription or API key is needed for local inference.

## What to try

- **Private typed question:** Settings → Meta AI → On this phone (the **Model** row with that provider, or **Without internet** with another provider) → download Gemma → **Ask privately on this phone**. Optionally select an already-imported still from the local Visor album. The photo is used only for that question. The question and answer are not written to the diary. See [the private entry and tests](PRIVATE-PHONE-QUESTION.md).
- **Glasses:** See [the hands-free settings and offline capabilities](on-phone-glasses.md). Selecting **On this phone** is different from automatic fallback when the internet drops. The model download alone does not install offline Android speech recognition or voices. This is still-photo Q&A, not continuous video analysis.
- **Diary:** Use search in the assistant history to filter voice notes, entries with photos, or explicitly marked offline fallback answers. Matches deep inside note transcripts show surrounding text. These are filters of existing records; they do not index the private question dialog.

## Desktop Windows test installer

The fork's standalone Windows build publishes an explicitly unsigned MSI plus its SHA-256; it never uses the upstream signing certificate. [Passing Windows test build](https://github.com/smikel/visor/actions/runs/52613523701), [MSI artifact (expires 5 January 2027)](https://github.com/smikel/visor/actions/runs/52613523701/artifacts/18184612252). The Windows installer is distinct from the Android on-phone AI APK; unsigned means Windows will show that the publisher is not verified. Do not treat it as an official release or replace a trusted signed install merely to test it. Explicit requests for signed builds require a valid signing token; no release was published.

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

## Verified review build

[Android APK build and unit tests](https://github.com/smikel/visor/actions/runs/52617992868) passed for code revision `12b24831a9e77759bca982d636a12271518c4832`, which was advanced to main after testing. The [test APK zip](https://github.com/smikel/visor/actions/runs/52617992868/artifacts/18186131429) includes `app-debug.apk` and its SHA-256 file. This CI artifact expires 5 January 2027; use the build commands above afterward. This is a debug test build, not a production-signed upgrade. The suite exercised production photo save, reopen, second edit and byte-exact restore with an Android Robolectric native graphics runtime. It does not assert real hardware capture or motion playback.

Other changes: [guided model/provider choices](QUESTION-ROUTING.md), [hands-free interruption and stale channel guards](hands-free-reliability.md), [local Home Assistant and explicit note reminders](HOME-ASSISTANT-PANEL.md), [reversible photo looks and safeguards](PHOTO-ENHANCEMENT.md). The travel panel supports local typed/still-photo questions, manually stored itinerary and dated exchange-rate conversion. Local voice recap is extractive; explicit timestamp-only reminders never send note content.

## What the evidence can and cannot tell you

The JVM routing tests use a substitute for inference. Separately, [the real-model CI run](https://github.com/smikel/visor/actions/runs/52615139027/job/162815139925) verified the pinned model checksum, loaded the actual 2.48 GB model into Google LiteRT-LM 0.20.1 on a Linux CPU, and invoked the production private-question path. It answered an arithmetic question, identified a red triangle through the private-question route and a blue circle through the isolated travel route under the same image prompt. Subsequent fixes only affected note timestamp formatting and photo editor JPEG decoding, not this inference route. These are real generated answers, not Pixel or glasses measurements. An Android build with passing unit tests also does not exercise pairing, camera capture, microphone and TTS availability, phone latency, memory, or network traffic. No handset or pair of glasses was modified.
