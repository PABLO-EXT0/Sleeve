# Sleeve

A fast photo and video gallery for Android 11 and newer. No internet permission, no AI, no accounts, no "memories".

The goal and the rules are in [CLAUDE.md](CLAUDE.md). The plan, what is done and what comes next are in [docs/PLAN.md](docs/PLAN.md).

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
| `CleanActivity.kt`, `Swipes.kt`, `Cleanup.kt` | Swiping through a month, an album or a collection to delete or keep, the last look before anything is deleted, and remembering what was kept. |
| `Compare.kt` | Two photos on one screen that zoom and move together. |
| `Later.kt` | Photos that go to the trash after some days: by a job when Media management is on, otherwise by asking when the app is opened. |
| `Sharing.kt`, `ShareViews.kt`, `Shrink.kt` | Share, and Share smaller: makes the copies that are sent, and shows how big they are. |
| `Place.kt` | Wipes the place a photo or video was taken, without compressing it again. |
| `OneTap.kt` | One-tap send to a favorite app. |
| `PdfActivity.kt`, `Pdf.kt` | Photos as pages of a PDF: putting them in order, and writing the file. |
| `Filing.kt`, `Tray.kt` | Swiping a photo up in the viewer to drop it on an album, and choosing the albums for that. |
| `Notes.kt`, `NoteSheet.kt` | Notes on photos: storage, following a photo that moves or gets a new number, spelling for search, and the sheet to write one. |
| `Acts.kt` | The list of everything that can be done with photos. The bars and More sheets are made from it. |
| `Actions.kt` | Everything that changes files: move, copy, rename, rotate, trash, and taking a move back. |
| `Deck.kt`, `CardsActivity.kt` | The colors of the cards, with text that always stands out on them, and the screen to change them. |
| `CoverActivity.kt` | Picks the photo on the front of an album. |
| `ButtonsActivity.kt` | Chooses the buttons under a photo. |
| `PreviewScreen.kt` | What those screens share: a preview that stays in sight, and things to drag into another order. |
| `LockedActivity.kt`, `Gate.kt`, `LockedActs.kt` | The locked album: the keypad in front of it, the grid behind it, and moving photos in and out. |
| `Locked.kt` | Opens the album with the PIN, locks it when the app leaves the screen, and lets the viewer read from it. |
| `LockedStore.kt` | Its files and index, and what happens to them when moving is cut off at any point. |
| `Seal.kt`, `LockedKeys.kt` | The encryption, the wrapped key, and the waits after wrong PINs. |

### The locked album

Photos are encrypted with AES-256-GCM in chunks of 64 KB, each file with its own key. Those keys come from one random key, which is wrapped with the PIN (PBKDF2) and a key in the phone's secure hardware. Copied files can't be tried out on another machine. Someone who can run code as this app on the unlocked phone can still see what the user sees while the album is open, and a short PIN can be guessed on a phone whose system has been taken over. There is no way back from a forgotten PIN.

Tests draw real pixels on the computer with Robolectric. The pictures land in `build/shots/`.

Fonts: Instrument Sans and League Gothic, both under the SIL Open Font License.
