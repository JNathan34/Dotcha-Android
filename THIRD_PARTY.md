# Source and component notices

## Dotcha

This is an independent personal Android port of [incago/Dotcha](https://github.com/incago/Dotcha/tree/93fa7a84f8a3d1317cac06365f08a346384fbed5), revision `93fa7a84f8a3d1317cac06365f08a346384fbed5`, build 51.

The original project supplies the design, DotAvatar and DotSpecs images, six short user-interface cues, the original Signal.js and Visual.js bodies, test fixtures, translated catalogues, command rules and behavioural reference. The SwiftUI, AVFoundation, CallKit, WebKit, App Intents and platform glue have been reimplemented in Kotlin for Android. The two upstream JavaScript test suites load the scripts from the Android asset paths. The Android application includes its own WebView bridge. The reference scripts retain their original comments describing the iOS host.

The three additional Android call status sounds are original PCM effects. [The generator](tools/generate_call_tones.py) recreates them with the Python standard library.

The upstream checkout contains specific dependency notices. No project-wide redistribution licence was identified at this revision. This public Android port preserves attribution to the upstream authors. No additional rights to the original code or assets are granted by this project.

## Libraries and supporting work

- The original signalling code acknowledges [Dot Watch](https://github.com/jyh1/dot-watch/tree/82e86fb45c2bcbb8acf47471c49b9cae49a8d193). The [MIT notice](app/src/main/assets/DotWatch-LICENSE.txt) is bundled. Its upstream photo flow also credits [BotArk](https://github.com/qybaihe/botark/blob/bb0d6f532abedaf8362d4b4e9c1eaf165643b58c/src/main/dot/dotClient.ts#L939-L1008).
- [Meta Wearables Device Access Toolkit for Android](https://github.com/meta/meta-wearables-dat-android) 1.2.0 supplies core, camera and inputs. Its mock device kit is debug-only. See [Meta Wearables Developer Terms](https://wearables.developer.meta.com/terms) and [Acceptable Use Policy](https://wearables.developer.meta.com/acceptable-use-policy).
- [WebRTC for Android](https://github.com/webrtc-sdk/android) 150.7871.10 and the [WebRTC project notice](app/src/main/assets/WebRTC-LICENSE.txt).
- [Vosk Android](https://github.com/alphacep/vosk-api) 0.3.75, JNA 5.18.1 and [vosk-model-small-en-us-0.15](https://alphacephei.com/vosk/models). The original model ZIP is packaged unchanged as `commands-en.zip`. SHA-256 `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498`.
- AndroidX, Jetpack Compose, Kotlin, Gradle and supporting libraries retain their respective notices. A copy of the [Apache License 2.0](app/src/main/assets/Apache-2.0.txt) is included. See [JNA's licence options](https://github.com/java-native-access/jna/blob/master/LICENSE).

This project is not endorsed by the upstream authors, Meta, Samsung or OpenAI.
