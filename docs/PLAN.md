# Plan and status

As of 24 December 2026, version 0.7.0. Keep this file up to date in the same pull request as the work.

## Where things stand

| Phase | What | Status |
| --- | --- | --- |
| 1 | Deck design, Focus, instant opening, photo editor | Done, in #1 |
| 2 | Everyday tools and personal touches | Done, in #2 to #6 |
| 2b | Help with a forgotten PIN | Done, in #7 |
| 2c | GitHub as the way to reach the owner, and more movement | Done, in #11 |
| 3b | Updates from inside the app, and a release workflow | Built, not yet released. See [RELEASE.md](RELEASE.md) |
| 3 | Collage, joining screenshots, video tools | Done. The owner agreed to the clickable design. Collage is in #8, joining in #9 and the video tools in #10 |

The branch `claude/phase-2-locked` (#6) holds everything from #1 to #6 and points at `main`. #7 to #11 build on it in that order, and #11 has the latest code. Nothing was merged when this was written, so check what `main` has before you start.

The owner tries each phase on a real phone before the next one starts.

## Phase 1: done

- **Deck**: every day is a colored card in a stack. Tabs for Photos (screenshots included), Videos and Albums, plus favorites, large files, duplicates, trash and hidden albums.
- **Viewer and Focus**: the open photo alone on black, with the bars above and below it. A tap hides the bars and gives the photo the whole screen, and another tap brings them back.
- **Video player**: play, 10 seconds back and ahead, position, mute (other apps' music plays on), speed, turn the screen, and fill the screen.
- **Opens instantly**: the last view shows while the app looks for new photos.
- **Crop**: free, original, 1:1, 3:4, 4:3, 16:9 and 9:16. **Turn**: rotate, mirror, tilt to straighten.
- **Filters** with a strength slider, and saving your own filter.
- **Light and color**, and a gentle **one-tap fix** with a slider.
- **Doodle**: pen, highlighter, arrows, shapes, eraser. **Text**: fonts, any color, optional background.
- **Mosaic** by brush or box. The squares have a safe smallest size, and the saved copy doesn't hold what is under them.
- **Frames**: white, black, any color, rounded corners, Polaroid with a caption.
- **Copy colors** from one photo to many. Only colors, never the crop or drawings.
- **Back to original**, and opening an edited photo again to change the edit.

## Phase 2: done

- **Share smaller**: small or medium copies, with their size shown before sending.
- **Remove location** before sharing, as a setting and as a switch.
- **Photos to PDF**, with pages that can be dragged into order.
- **One-tap send** to a favorite app.
- **Swipe to clean up**: left to delete, right to keep, with a last look before anything is deleted.
- **Compare two photos** and keep the best.
- **Delete later**: a photo goes to the trash after some days.
- **Swipe up to file** a photo into one of up to four chosen albums.
- **Notes on photos** that search can find.
- **Card colors, album covers**, and **own buttons** under a photo.
- **Locked album** with a PIN, a password, or a fingerprint or face on top.
- **Forgotten PIN**: the owner of the app can help to open the album once, with a code that fits only that phone. The app says so when the album is set up, under "Forgot your PIN?" and in the album's options. The sheet links to the owner's GitHub page and copies the request for an issue there. Both the request and the code are safe in public: only the phone that asked can read the code. Anyone who holds the phone can ask, though, so the owner should be sure who is asking. Only the public key is in the app. The owner answers with `tools/unlock.html`.

## Movement: done

The cards slide into place when a tab or album opens, buttons spring under the finger, a new heart pops, and sheets, tools and notices rise into place. Rules: nothing waits for a movement, the app itself still opens without one, and a phone set to remove animations shows none.

## Phase 3: done

1. **Collage** (done): 2 to 9 photos in layouts with lines that can be dragged. Each photo can be moved, zoomed, turned, mirrored, swapped and replaced. Five shapes, and a plain border with any color and round corners. No decorations.
2. **Join screenshots** (done): 2 to 20 of them become one long picture. The app finds the matching parts by itself, leaves out the bars in between, and marks a join in red when it isn't sure. Every join can be dragged and clicks into place. The order can be changed.
3. **Video tools** (done), like a small CapCut with only the everyday things. Every edit saves a copy:
   - **Trim** with handles at both ends.
   - **Split and delete** a part in the middle.
   - **Crop** with the same shapes as photos, or free.
   - **Music** from the user's own files, with volume, a start point, and mute for the original sound.
   - **Text** over the video, with a place and a time.
   - **Save a frame** as a photo.
   - **Compress**: shows the quality now and one slightly smaller choice. No list of quality profiles. A "Compress more in VidSize" button, and "Shrink in VidSize" in the More sheet for one or several videos, send them to the owner's VidSize app (`ACTION_SEND`), which saves new files and leaves the originals. Locked videos are never sent. If VidSize isn't installed, Sleeve says so and offers https://vortexmc.space/vidsize/.

## Working with the owner's other apps

- **Send with Boxcar** in the More sheet (and on a bar, if chosen) for photos and videos, with Boxcar's own icon when it is installed. Android's share menu shows Boxcar first too. It leaves out the location when that setting is on. If Boxcar is missing or too old, Sleeve says so.
- **Receiving**: other apps can share photos and videos to Sleeve. A sheet offers Locked or the gallery (album Received). The action `space.vortexmc.sleeve.action.ADD_LOCKED` goes straight to the PIN. What is already in the gallery is moved into Locked; a file from outside it goes in without ever showing in the gallery, and the sender keeps its own copy. Other files than photos and videos are not taken.
- Locked photos leave only through Share inside Locked, which asks first.

## Inside Locked: favorites, filters and albums

A heart under an open photo and in the bar while selecting. Chips above the grid show All, Favorites, Photos, Videos or Screenshots, and albums of its own that can be made, renamed and deleted. A photo is in one album at most, and deleting an album keeps what is in it. Hearts and album names are only in the encrypted index, so they stay with a kept album. A heart goes along when a photo is moved out, an album doesn't. Not yet tried on a real phone.

A Sort button at the top orders what is shown: newest, oldest, last locked, name, largest, smallest, longest or shortest videos. The choice is remembered, and swiping in the viewer and video search follow it. Days are only shown as cards for newest and oldest. Two more chips, Large (10 MB and up) and No album (once there are albums). Photos and videos locked before 0.15.0 have no noted time, so "last locked" takes them in the order of the index.

## Video search by name

A button with a play sign in a magnifier, on the Videos and Albums tabs, and inside the open locked album. Results narrow with every letter typed, matching any part of a video's own name. Locked videos are only found from inside the locked album. Not yet tried on a real phone, above all the keyboard.

## Increase protection

Videos that were locked instantly can be fully encrypted afterwards. It carries on with Locked closed, Sleeve closed or the screen off, with a progress notification that shows no names or pictures. The album locks as usual: the work holds only the keys of the videos it was given, in memory, so after a restart of the phone it waits until Locked is opened again. Not yet tried on a real phone.

## Updates

The owner chose that Sleeve may use the internet for updating itself, and for nothing else. Settings has "Check for updates", and the app looks once a day on its own. It only offers a higher version, checks the download's checksum, name, version and signing key, and Android asks before anything is installed. The release workflow publishes the APK and the feed after the owner approves.

## The locked album after reinstalling

The owner asked that locked photos, still encrypted, are there again after removing and installing the app. Built as a choice in the album's options; see the README for how it works and what it costs in safety.

## Later

- **Pro edits**: opens a video in the owner's future video editor, once that exists.

Buttons for apps that aren't ready stay hidden.

## Left out on purpose

- Removing people, blurred backgrounds, person stickers and improving quality. They need AI or can't be done well enough.
- Beautify, fixing slanted angles, and before and after pictures (collage covers those).
- Cloud backup, memories and accounts.

## Not checked yet

All tests pass. On an emulated phone these worked: opening, the viewer, cropping, a filter, mosaic, saving, opening the edit again, moving a photo into the locked album and back out, saying no to Android's question, the Share smaller sheet, and swiping in Clean up. These still need a real phone:

- How smooth it feels, above all scrolling, quick flicks in the viewer and pinching. The emulator is too slow to tell.
- The keyboard with notes, text and search.
- Real HEIC, motion and HDR photos, in the editor and when removing the location.
- The app list of One-tap send.
- Fingerprint and face unlock.
- Keeping the locked album after reinstalling, on a real phone: the "All files access" switch, moving a large album, removing Sleeve and finding the album again, and how long a PIN check takes there.
- Moving in on a real phone: that Android's one question at the start lets each original be removed (if not, it asks about deleting at the end, as before), and how long large videos take.
- Instant locking of big videos on a real phone: that the video is moved, disappears from every gallery, plays in Locked and comes back with its date.
- Sending to Boxcar and receiving from Boxcar and VidSize on a real phone, above all a large video straight into Locked.
- Sending an unlock request through a real chat app, and pasting the code.
- Pinching and dragging in a collage.
- Joining real screenshots from the apps the owner uses, above all chats with a picture behind them.
- Delete later with Media management on, over several days.
- Thousands of photos on a phone with little memory.
- A first release through GitHub, and then an update from it on a real phone.

## Open questions for the owner

- Which phone is it? That decides what to test first.
- Is Sleeve the final name? The package is `space.vortexmc.sleeve`, which can't change after the first public release.
- Releases are signed with a new key only, so the installed test build has to be removed once, after its locked album is emptied ([RELEASE.md](RELEASE.md)).
