# Sleeve: read this first

Sleeve is an Android albums (gallery) app that its owner will use every day in place of the one that came with the phone. This file holds the goal and the rules. [docs/PLAN.md](docs/PLAN.md) holds every agreed feature, what is done, what comes next and what hasn't been checked. [README.md](README.md) says how to build it and which file does what.

## Goal

A fast, responsive albums app with many features that get real use, and nothing that gets in the way.

## Rules from the owner

- **Do it right or leave it out.** No half-working features. Quality comes before the number of features.
- **No AI in the app.** No memories, no accounts, no other bloat. The app has internet permission for updating itself only (`Updates.kt`). Nothing else may use the network.
- **Fast first.** Photos must show at once when the app opens, and scrolling must stay smooth.
- **Never destroy an original.** Edits are saved as copies, and the way back to the original stays open.
- **Merge nothing.** Open a pull request for every finished step, each building on the one before, and stop there. The owner merges. When there are several, say which one holds the latest code.
- **One phase at a time.** Phase 3 starts when the owner says so.
- **New screens:** show the design before building it, as something that can be clicked. Still pictures of screens didn't work for the owner.
- **Releases wait for approval.** Only the `release` environment signs and publishes, after the owner's approval ([docs/RELEASE.md](docs/RELEASE.md)). Nothing else writes the `feed` branch.
- **This repository is public.** No personal names, private notes, keys or passwords in code, commits or pull requests. A test must not need a real person's photo.
- **The key that unlocks forgotten albums stays with the owner.** Only its public half may be in this repository. Never ask for the private one.
- **Leave VidSize alone.** It is another app of the owner, who will change it.

## The look

The design is called Deck: every day is a colored card in a stack, slightly tilted, on near-black. Headings are League Gothic, everything else is Instrument Sans. Main colors: cream, teal, blue, pink and yellow. The user can change the card colors. New screens use the pieces that exist: `Screen`, `Sheet`, `GridScreen`, `PreviewScreen` and `tool()`.

Words in the app are short, plain and friendly. They say what happens, and what to do if it didn't work.

## Working on it

- Kotlin and Android Views, no Compose. Few libraries, on purpose: ask before adding one.
- Everything that can be done with a photo is one entry in `Acts.kt`. Add it there, and the bars, the More sheet and the Buttons screen follow.
- A photo edit is a recipe (`Edit.kt`). The preview and the saved file both go through `Render.kt`, so they can't differ.
- Every photo has a number that Android can change or reuse. Look at how `Notes.kt` and `Edits.kt` follow a photo before storing anything about one.
- Anything that lists or shares photos must handle locked ones (`Media.locked`): they have no address other apps can read.
- Deleting, moving and changing files goes through `Actions.kt`, because Android asks the user first and the answer can be no.
- There is no Gradle wrapper. The project was built with Gradle 9.9.4 and JDK 21.
- Tests run on the computer with Robolectric and draw real screens. After a change to a screen, look at its picture in `build/shots/`.
- `gradle :app:testDebugUnitTest --tests '*Notes*'` runs one group. The whole set takes about three minutes.
- `gradle :app:assembleDebug -Pside=.name` makes a test app that sits next to the normal one.
- An update only installs over an app signed with the same key. Taking the app off the phone also deletes the photos in its locked album, so move them out first.
