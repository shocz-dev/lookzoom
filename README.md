# LookZoom

## Download the app

- Open the release page on your phone: https://github.com/shocz-dev/lookzoom/releases/tag/v1.0
- Download `look-zoom.apk` and open it. Allow install from unknown apps when Android asks.
- Direct link: https://github.com/shocz-dev/lookzoom/releases/download/v1.0/look-zoom.apk

The APK is a debug build. It is not signed for the Play Store.

LookZoom is an Android camera app. It opens the back camera. One button starts a guide that scans the camera view, finds the best picture it can take, shows an orange rectangle around it, auto-zooms, then takes a picture. It works in the same way as the **Framed** app on iPhone.

## What the app does

- Shows a full-screen camera preview with a 3×3 grid.
- Uses the camera at its best picture quality: 16:9 preview at 1920×1080, photos at the best 16:9 size of the camera, top JPEG quality, and the camera's maximum quality mode.
- On first use it asks for the camera permission.
- Tap the round button (**Start guide**):
  - The app scans the camera view for about 2.5 seconds and finds the best picture it can take: a clear subject that is large, has room around it, and often shows a place, plant or other scene. It uses an on-device object finder, so it works offline.
  - An **orange rectangle** marks the best picture. The app sets this one rectangle after the scan and it stays still on the screen, so it is easy to aim. No other rectangle is shown later.
  - A white **dot** with an orange ring marks the center of the screen (where the camera points now). A dashed orange **line** joins the dot to the middle of the subject in the camera view now (with a small orange dot there). The small orange dot and the line move with the camera when you turn the phone.
  - Move the phone to bring the subject to the center dot and make the line short. When the subject reaches the center dot, the rectangle gets a soft orange fill.
  - Then the camera zooms in from 1× to 4× (or the camera's maximum). The zoom bar highlights the nearest level.
  - If the subject moves away from the center dot, the zoom goes back to 1×.
  - At the top zoom the app takes **one picture** and saves it in the phone gallery, in the folder `Pictures/LookZoom`. Then the guide stops.
- Tap the zoom bar (**.5x 1x 2x 4x 8x**) to set a fixed zoom. Levels the camera does not support are dimmed.
- Tap the round arrows icon to switch between the back and front camera.
- Tap **Stop guide** to hide the guide and reset the zoom to 1×.

The guide uses on-device object detection (ML Kit). It picks the best frame from the objects it finds and gives a small boost to scene labels. It does not truly judge beauty like the AI in Framed.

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

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The release page publishes it as `look-zoom.apk`.

## Project layout

```
app/src/main/java/com/lookzoom/app/MainActivity.kt       Camera preview, object finder, guide, zoom, photo capture
app/src/main/java/com/lookzoom/app/GuideOverlayView.kt   Draws the grid, the orange rectangle, the dot and the guide line
app/src/main/res/layout/activity_main.xml                Screen layout
```

## Permissions

- `CAMERA` – used to show the camera preview, to zoom and to take the picture.
- The app saves the picture to the shared gallery. No extra permission is needed on Android 10 or newer. On Android 7–9 the picture is saved in the app's own pictures folder.
