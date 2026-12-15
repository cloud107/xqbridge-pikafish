# Pikafish for Android

The two packaged ARM64 libraries come from [Chinese Chess Fish Android tag-553](https://github.com/zfdang/chinese-chess-fish-android/releases/tag/tag-553). This directory contains the matching [JNI and engine sources](https://github.com/zfdang/chinese-chess-fish-android/tree/c89b333dc9999742c772ff43bcb1c16d8a290853/app/src/main/cpp/pikafish), the NDK application makefile and the upstream Android project's MIT notice. The engine is distributed under [GPLv3](pikafish/Copying.txt). See [UPSTREAM.md](pikafish/UPSTREAM.md) for the exact Pikafish revision and changes. The [NNUE terms](../../app/src/main/assets/pikafish/NNUE-License.md) are separate.

The app build uses the checked-in libraries under `app/src/main/jniLibs/arm64-v8a`. To rebuild the two shared libraries from the repository root, set ANDROID_NDK_HOME to the Android NDK 27.0.12077973 directory. Run the Pikafish makefile directly. The unrelated nativeutil module from the upstream application is not needed.

```sh
src="$PWD/third_party/pikafish-android"
"$ANDROID_NDK_HOME/ndk-build" \
  NDK_PROJECT_PATH=null APP_BUILD_SCRIPT="$src/pikafish/Android.mk" \
  NDK_APPLICATION_MK="$src/Application.mk" APP_PLATFORM=android-26 \
  NDK_OUT="$PWD/build/ndk/obj" NDK_LIBS_OUT="$PWD/build/ndk/libs"
cp build/ndk/libs/arm64-v8a/libpikafish*.so app/src/main/jniLibs/arm64-v8a/
./gradlew assembleRelease
```

This produces the standard ARMv8 and ARMv8.2 dot-product variants. The JNI interface and CPU selection for XQBridge are in [NativeBridge.java](../../app/src/main/java/com/zfdang/chess/engine/NativeBridge.java).
