# LookZoom

## Download the app

- Open the release page on your phone: https://github.com/shocz-dev/lookzoom/releases/tag/v1.0
- Download `app-debug.apk` and open it. Allow install from unknown apps when Android asks.
- The release page also has a direct link: https://github.com/shocz-dev/lookzoom/releases/download/v1.0/app-debug.apk
- Backup link: https://gofile.io/d/IClwZh4L

The APK is a debug build. It is not signed for the Play Store.

LookZoom is an Android camera app. It opens the back camera. One button starts a guide that finds the best object in the camera view, points where to look, auto-zooms, then takes a picture.

## What the app does

- Shows a full-screen camera preview with a 3×3 grid.
- Uses the camera at its best picture quality: 16:9 preview at 1920×1080, photos at the best 16:9 size of the camera, top JPEG quality, and the camera's maximum quality mode.
- On first use it asks for the camera permission.
- Tap the round button (**Start guide**):
  - The app looks at the camera view and finds the best object to photograph: an object with a clear outline, that is large and near the middle of the screen. It uses an on-device object finder, so it works offline.
  - An **orange rectangle** marks that object. The rectangle follows the object when the phone moves.
  - A white **dot** with an orange ring marks the center of the screen (where the camera points now). A dashed orange line leads from the dot to the rectangle.
  - A hint tells you what to move:
    - **Turn left** / **Turn right** – turn the phone until the rectangle is in the middle.
    - **Tilt up** / **Tilt down** – tilt the phone until the rectangle is in the middle.
    - **Hold still** – the dot is inside the rectangle. The rectangle gets a soft orange fill.
    - **Point the camera at something** – the app found no object yet.
  - When the dot is inside the rectangle, the camera zooms in from 1× to 4× (or the camera's maximum). The zoom bar highlights the nearest level.
  - If the dot leaves the rectangle, the zoom goes back to 1×.
  - At the top zoom the app takes **one picture** and saves it in the phone gallery, in the folder `Pictures/LookZoom`. Then the guide stops.
- Tap the zoom bar (**.5x 1x 2x 4x 8x**) to set a fixed zoom. Levels the camera does not support are dimmed.
- Tap the round arrows icon to switch between the back and front camera.
- Tap **Stop guide** to hide the guide and reset the zoom to 1×.

The guide uses on-device object detection (ML Kit). It finds objects in the camera view; it does not name them or judge their beauty.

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
app/src/main/java/com/lookzoom/app/MainActivity.kt       Camera preview, object finder, guide, zoom, photo capture
app/src/main/java/com/lookzoom/app/GuideOverlayView.kt   Draws the grid, the orange rectangle, the dot, the dashed line and the hint
app/src/main/res/layout/activity_main.xml                Screen layout
```

## Permissions

- `CAMERA` – used to show the camera preview, to zoom and to take the picture.
- The app saves the picture to the shared gallery. No extra permission is needed on Android 10 or newer. On Android 7–9 the picture is saved in the app's own pictures folder.
