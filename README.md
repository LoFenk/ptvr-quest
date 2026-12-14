# Pepper Tube VR for Quest

Developer APK for Meta Quest 3 and 3S, ARM64, Android API 34 or newer. This viewer runs the Rust node inside its own process. A desktop is only needed to publish or relay a feed. It does not have to proxy headset playback.

## Build

Keep the [Rust node](https://github.com/LoFenk/ptvr-node) in the adjacent `ptvr-node` directory. Use JDK 17, Android SDK 36, NDK 27.1.12297006, Rust stable and an installed `aarch64-linux-android` target. Set `ANDROID_HOME`. The native build script supports macOS and Linux.

~~~sh
rustup target add aarch64-linux-android
./native.sh --locked
./gradlew :app:assembleDebug
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose app/build/outputs/apk/debug/app-debug.apk
~~~

Rerun `native.sh` after Rust changes. It builds the JNI library and stages it in the ignored `jniLibs/arm64-v8a` directory. The Gradle wrapper uses Gradle 9.0.0. The project uses the Meta Spatial SDK 0.15.0 and Media3 1.8.0.

## Expected headset workflow

1. On a trusted LAN, open **Broadcast** in the current desktop app and publish a panorama test pattern or a camera feed. Wait for at least three fragments.
2. With an authorized development headset, install the debug APK using the normal development tools. For example, run `adb install -r app/build/outputs/apk/debug/app-debug.apk` with the intended headset selected. The local build has not been installed or exercised on hardware.
3. Open Pepper Tube VR. The app starts its own identity and LAN discovery. If multicast discovery fails, use **Network → Connect manually** on the desktop to copy the publisher’s reachable address and enter it in the headset’s address field. Search by title, description, tag or nickname.
4. Select a ready broadcast. The headset shows its profile credit and labels LAN and internet routes. Selecting a LAN route requires free playback even if the route changes before the node receives the command. New profiles start with 1 GB and internet sessions can use up to 1 GB each. Media3 reads loopback HLS and sends decoded frames to a 16:9 virtual screen for 2D or the selected panoramic surface for VR. Back or B should return to the list. The app requests playback shutdown on pause.
5. The headset keeps its identity and node database in app-private files. This build excludes them from cloud backup and device transfer. Removing app data can permanently lose this profile.

## Hardware validation still required

Check controller text entry, multicast discovery, 2D screen position and aspect ratio, stereo orientation using distinct left and right test images, horizon and recentering, decoder capacity, audio sync, thermal behavior, networking after suspend and reliable stop. The synthetic stereo pattern duplicates one eye. It validates transport and layout selection only. The viewer has no broadcast control or background relay UI. The Android network policy permits cleartext HTTP only on loopback. Peer discovery listens on all IPv4 interfaces. Use test media and trusted peers.
