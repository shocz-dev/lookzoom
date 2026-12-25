# LookZoom

## Download the app

- Open the release page on your phone: https://github.com/shocz-dev/lookzoom/releases/tag/v1.0
- Download `app-debug.apk` and open it. Allow install from unknown apps when Android asks.
- The release page also has a direct link: https://github.com/shocz-dev/lookzoom/releases/download/v1.0/app-debug.apk
- Backup link: https://gofile.io/d/IClwZh4L

The APK is a debug build. It is not signed for the Play Store.

LookZoom is an Android camera app. It opens the back camera. One button starts a guide that points where to aim the phone and zooms the camera in and out.

## What the app does

- Shows a full-screen camera preview with a 3×3 grid.
- On first use it asks for the camera permission.
- Tap the round button (**Start guide**):
  - A yellow box shows how to move the phone. A dashed yellow line leads to a yellow crosshair in the center.
  - A hint tells you what to do:
    - **Look up** / **Look down** – aim the camera higher or lower.
    - **Tilt left** / **Tilt right** – make the phone level.
    - **Straight ahead** – the box sits on the crosshair and gets a soft yellow fill.
  - The camera zooms in and out in a smooth loop between 1× and 4× (or the camera's maximum). The zoom bar highlights the nearest level.
- Tap the zoom bar (**.5x 1x 2x 4x 8x**) to set a fixed zoom. Levels the camera does not support are dimmed.
- Tap the round arrows icon to switch between the back and front camera.
- Tap **Stop guide** to hide the guide, stop the zoom and reset the zoom to 1×.

The guide uses the phone's accelerometer. It tells you how to aim the camera. It does not detect objects in the picture.

## Requirements

- Android 7.0 (API 24) or newer
- A phone with a camera
- To build: Android Studio (or JDK 17 and the Android SDK, platform 34)

## Build and run

### Android Studio

1. Open the project folder in Android Studio.
2. Let Gradle sync.
3. Connect a phone or start an emulator with a camera.
4. Press **Run**.

### Command line

```bash
# Set ANDROID_HOME to your Android SDK folder first.
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Project layout

```
app/src/main/java/com/lookzoom/app/MainActivity.kt       Camera preview, guide button, sensors, zoom loop
app/src/main/java/com/lookzoom/app/GuideOverlayView.kt   Draws the grid, the yellow box, the dashed line and the crosshair
app/src/main/res/layout/activity_main.xml                Screen layout
```

## Permissions

- `CAMERA` – used to show the camera preview and to zoom.
