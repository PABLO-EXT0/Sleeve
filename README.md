# Sleeve

A fast photo and video gallery for Android 11 and newer. No internet permission, no AI, no accounts, no "memories".

## Build

Needs JDK 17 or newer and the Android SDK (platform 37).

```
gradle :app:testDebugUnitTest :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`. It is signed with `test-key.jks` if that file exists (alias `test`, passwords `sleeve-test`). It is a throwaway key for test builds and is not in the repository. Make a private key before the first public release: Android won't update an app across different keys.

## Code

| File | What it does |
| --- | --- |
| `Library.kt` | Reads the phone's media store and keeps the list current. Settings live here too. |
| `Model.kt` | Photos, albums, date headings, sorting and search. Covered by the unit tests. |
| `Thumbs.kt` | Loads grid thumbnails, newest request first, and keeps them on the GPU. |
| `Stack.kt` | The pile of cards: scrolling, stacking, touch and the fast-scroll handle, in one view that draws only what is on screen. |
| `Grid.kt` | Photos on those cards: pinch to resize, drag to select. |
| `Snapshot.kt` | Keeps the newest items in a small file, so the app opens with photos already there. |
| `MainActivity.kt`, `Albums.kt` | Photos, Screenshots and Albums tabs, plus the screen for one album, trash or search. |
| `ViewerActivity.kt`, `Page.kt`, `Stage.kt`, `Strip.kt`, `Playback.kt`, `Previews.kt`, `Details.kt` | Full-screen photos and videos: the cards, gestures, filmstrip, video controls and details. |
| `Edit.kt`, `Render.kt` | A photo edit is a recipe, not a changed picture. The preview and the saved file go through the same steps. |
| `EditorActivity.kt`, `EditorView.kt`, `Tool.kt` | The photo editor. Each tab is a `Tool` in its own file: `CropTool.kt`, `FilterTool.kt`, `LightTool.kt`, `DrawTool.kt`, `TextTool.kt`, `MosaicTool.kt`, `FrameTool.kt`. |
| `Tones.kt`, `ColorMath.kt`, `Filters.kt`, `Fix.kt`, `Marks.kt`, `Mosaics.kt`, `Frames.kt`, `CropMath.kt` | What the tools do to the picture. |
| `Edits.kt` | Saves edited copies, remembers their recipes, copies colors to other photos and goes back to the original. |
| `Acts.kt` | The list of everything that can be done with photos. The bars and More sheets are made from it. |
| `Actions.kt` | Everything that changes files: move, copy, rename, rotate, trash. |
| `LockedActivity.kt`, `Gate.kt`, `LockedActs.kt` | The locked album: the keypad in front of it, the grid behind it, and moving photos in and out. |
| `Locked.kt` | Opens the album with the PIN, locks it when the app leaves the screen, and lets the viewer read from it. |
| `LockedStore.kt` | Its files and index, and what happens to them when moving is cut off at any point. |
| `Seal.kt`, `LockedKeys.kt` | The encryption, the wrapped key, and the waits after wrong PINs. |

### The locked album

Photos are encrypted with AES-256-GCM in chunks of 64 KB, each file with its own key. Those keys come from one random key, which is wrapped with the PIN (PBKDF2) and a key in the phone's secure hardware. Copied files can't be tried out on another machine. Someone who can run code as this app on the unlocked phone can still see what the user sees while the album is open, and a short PIN can be guessed on a phone whose system has been taken over. There is no way back from a forgotten PIN.

Tests draw real pixels on the computer with Robolectric. The pictures land in `build/shots/`.

Fonts: Instrument Sans and League Gothic, both under the SIL Open Font License.
