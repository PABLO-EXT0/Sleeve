# Sleeve

A fast photo and video gallery for Android 11 and newer. It goes online only to update itself. No AI, no accounts, no "memories".

The goal and the rules are in [CLAUDE.md](CLAUDE.md). The plan, what is done and what comes next are in [docs/PLAN.md](docs/PLAN.md).

## Build

Needs JDK 17 or newer and the Android SDK (platform 37).

```
gradle :app:testDebugUnitTest :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`. It is signed with `test-key.jks` if that file exists (alias `test`, passwords `sleeve-test`). It is a throwaway key for test builds and is not in the repository. Releases are signed with a private key by the release workflow: see [docs/RELEASE.md](docs/RELEASE.md). Android won't update an app across different keys, unless the old one handed over to the new one.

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
| `Making.kt` | What the screens that make something new share: the frame around them, saving a new file, and picking a photo. |
| `Collage.kt`, `CollageActivity.kt` | Collages: the layouts and how a photo lies in its place, and the screen where everything is dragged. The preview and the saved picture are drawn by the same code. |
| `Join.kt`, `JoinActivity.kt` | Screenshots joined into one long picture: finding out where the next one goes on, and the screen to check and move the joins. |
| `Video.kt`, `VideoActivity.kt`, `VideoViews.kt` | Video tools: what is to be done with a video, the screen with its player, and the strip, the crop and the words that are dragged there. |
| `VideoSave.kt` | Makes the new video with Media3 Transformer. The picture is only made again if it has to be. |
| `Neighbors.kt` | The owner's other apps (VidSize, Boxcar): sending to them as plain Android shares. |
| `ReceiveActivity.kt`, `Incoming.kt` | Photos and videos other apps send: saved to the album Received, or moved into Locked behind the PIN. |
| `Later.kt` | Photos that go to the trash after some days: by a job when Media management is on, otherwise by asking when the app is opened. |
| `Sharing.kt`, `ShareViews.kt`, `Shrink.kt` | Share, and Share smaller: makes the copies that are sent, and shows how big they are. |
| `Place.kt` | Wipes the place a photo or video was taken, without compressing it again. |
| `OneTap.kt` | One-tap send to a favorite app. |
| `PdfActivity.kt`, `Pdf.kt` | Photos as pages of a PDF: putting them in order, and writing the file. |
| `Filing.kt`, `Tray.kt` | Swiping a photo up in the viewer to drop it on an album, and choosing the albums for that. |
| `Notes.kt`, `NoteSheet.kt` | Notes on photos: storage, following a photo that moves or gets a new number, spelling for search, and the sheet to write one. |
| `Motion.kt` | The small movements that answer a touch: springy buttons, and things that pop or rise into place. `Stack.kt` deals the cards when a tab or album opens. |
| `Updates.kt`, `Updating.kt` | Updating from this repository's releases, the only use of the internet: the daily look, the download, the checks and Android's installer. |
| `Acts.kt` | The list of everything that can be done with photos. The bars and More sheets are made from it. |
| `Actions.kt` | Everything that changes files: move, copy, rename, rotate, trash, and taking a move back. |
| `Deck.kt`, `CardsActivity.kt` | The colors of the cards, with text that always stands out on them, and the screen to change them. |
| `CoverActivity.kt` | Picks the photo on the front of an album. |
| `ButtonsActivity.kt` | Chooses the buttons under a photo. |
| `PreviewScreen.kt` | What those screens share: a preview that stays in sight, and things to drag into another order. |
| `LockedActivity.kt`, `Gate.kt`, `LockedActs.kt` | The locked album: the keypad in front of it, the grid behind it, and moving photos in and out. |
| `Locked.kt` | Opens the album with the PIN, locks it when the app leaves the screen, and lets the viewer read from it. |
| `LockedStore.kt` | Its files and index, and what happens to them when moving is cut off at any point. |
| `ProtectService.kt` | Keeps full protection going when Sleeve is closed, and shows the notification. |
| `Seal.kt`, `LockedKeys.kt` | The encryption, the wrapped key, and the waits after wrong PINs. |
| `LockedPlace.kt`, `Scrypt.kt` | Keeping the album after reinstalling: where its files are and moving them, and the slow key from the PIN. |
| `Owner.kt`, `tools/unlock.html` | The owner's help with a forgotten PIN: the app's side with the public key, and the owner's page with the private one. |

### The locked album

Inside it, photos and videos can have a heart and be put into albums, and chips above the grid narrow what is shown. Both are written only in the album's encrypted index.

Photos are encrypted with AES-256-GCM in chunks of 64 KB, each file with its own key. Those keys come from one random key, which is wrapped with the PIN (PBKDF2) and a key in the phone's secure hardware. While the album is inside the app, copied files can't be tried out on another machine. Someone who can run code as this app on the unlocked phone can still see what the user sees while the album is open, and a short PIN can be guessed on a phone whose system has been taken over.

**Videos are moved, not copied** (over 8 MB, with "All files access"). Only a 64th at each end (1 to 16 MB) is encrypted, checked and kept in the album; then the file is moved to a hidden folder and those parts of it are blanked. That takes seconds and no extra space, and moving it out writes them back. The middle of the video is not encrypted, so someone who copies the file off the phone could repair and watch most of it. The owner chose this trade for speed.

In the album these videos are marked "Light", and **Increase protection** encrypts them completely, one at a time, while the album stays usable. It needs as much free space as the video that is being done, and carries on after Locked has closed, with Sleeve closed or the screen off, showing a notification with no names or pictures. The album locks as usual: the work holds only the keys of the videos it was given, in memory. If Android stops it or the phone restarts, it carries on the next time Locked is opened.

Moving in asks Android once, at the start. Each original is removed as soon as its copy has been read back, checked and written into the index (small files a few at a time), so only the file being moved needs room twice. Where Android still won't let an original go, it asks about deleting at the end. Stopping keeps what has moved and leaves the rest in the gallery.

### Keeping it after reinstalling

Off until the user turns it on in the album's options. The files then move to `Documents/Sleeve locked album`, which Android keeps when the app is removed, and Sleeve asks for "All files access" to reach it. A new install finds it with "I had a locked album before".

The phone's secure hardware forgets Sleeve's key on removal, so the key file gets a second wrap made from the PIN alone (scrypt, 32 MB a guess). This is weaker than the album inside the app: whoever copies the folder can try PINs on a computer. A PIN of 6 digits falls in hours or days, which is why the app asks for at least that, or a password of 8 characters, and says so. After a new install the first right PIN ties the album to the new phone key again, and the wrap without the phone stays for the next time.

A move copies every file, checks every byte, switches in one step and only then deletes the old files. The keys are copied first, so a move cut off by removing the app still brings back what had arrived. Another app with access to all files can read the encrypted files or delete them.

Moving the album back inside the app removes the folder and the wrap without the phone. Copies of the folder made earlier still open with the PIN of that time.

### A forgotten PIN

The owner of the app can help to open a locked album once. The app holds only the owner's public key.

1. The album keeps a second copy of its key. It is wrapped with a secret that only the owner's private key can work out again, together with the key in the phone's secure hardware.
2. "Forgot your PIN?" makes a request, which the user sends to the owner in any chat. The app never sends it by itself.
3. The owner pastes it into `tools/unlock.html` and sends back the code. The code fits only that request on that phone. Setting the new PIN uses it up, and remembering the old PIN cancels the request.

The owner can't see any photo this way: what the request holds is useless without the phone. For a kept album, the owner's answer also works after reinstalling, so there it is useless without the phone or the folder, and whoever has a copy of the folder can send a request too. The other side of it is that whoever has the unlocked phone in hand can send a request, so the owner has to make sure who is asking.

The public key is `Owner.KEY`. If it is empty, the app offers no help and says that a forgotten PIN can't be reset. Albums from before get the help the next time they are opened. After a change of the key, an album can't be helped until it was opened once more, so better never change it. `node tools/unlock.test.mjs` checks the page's calculations.

Tests draw real pixels on the computer with Robolectric. The pictures land in `build/shots/`.

Fonts: Instrument Sans and League Gothic, both under the SIL Open Font License.

## License

GPL-3.0-only, see [LICENSE](LICENSE).

Font licenses are in [docs/licenses](docs/licenses).
