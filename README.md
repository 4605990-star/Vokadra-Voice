# Vokadra Voice

Independent, GPL-licensed Android recognition service for Russian and Chinese. It exposes Android's standard SpeechRecognizer interface and can run separately from any client app. The first recognition in a language downloads its model from this public GitHub repository. The service verifies every download and stores it in its own app storage. Audio stays on the device and is discarded after recognition.

## Source and models

The service and its source are licensed GPL-3.0-or-later. TinyASR, its WebAssembly binary and the model weights come unchanged from [TinyASR at f23187c](https://github.com/dkaraush/tinyasr/tree/f23187c8fe49c6a6bb6ddf4ff887a8dfa25d9784). The [upstream WebAssembly build script](https://github.com/dkaraush/tinyasr/blob/f23187c8fe49c6a6bb6ddf4ff887a8dfa25d9784/web/build.sh) and upstream source at that revision are the corresponding source for the bundled binary. The model attribution and license are in the [upstream README](https://github.com/dkaraush/tinyasr/blob/f23187c8fe49c6a6bb6ddf4ff887a8dfa25d9784/README.md). Silero VAD is MIT licensed.

Build the service with Gradle 8.13, JDK 17 or newer, and Android SDK 36. Run `gradle :app:assembleRelease` and use your distribution signing key for the resulting APK.
