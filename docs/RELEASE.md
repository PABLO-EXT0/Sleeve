# Releasing

## Every release

1. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, merge into
   `main`. The release workflow only shows up in Actions once it is on `main`.
2. **Actions, Sleeve release, Run workflow**, branch `main`, tick **Publish to
   the update feed**. Without the tick the run only tests, builds an unsigned
   APK and rehearses the signing with throwaway keys.
3. The `publish` job stops at **Review deployments**. Read what changed since
   the last release, `.github/` above all, then approve or reject. Whoever can
   write to `main` can change what the approved job runs with the secrets.

Approving signs the APK, creates the release `sleeve-v<version>` and commits
`latest.json` to the `feed` branch (the first release creates the branch). The
job's summary shows the **SHA-256 of the signing certificate**, which Orbit pins.

If a run fails after the release was created but before the feed was pushed,
delete that release and its tag, then run it again.

## Updating the test build that is already installed

Android only installs an update signed with the key of the installed app, or
with a new key that the old one has **handed over** to. The hand-over is a small
file called a lineage. It holds certificates, no private keys, and is committed
as `release/signing-lineage`. Do this **before the first release**, on your own
computer, in a bash terminal. `apksigner` is in the Android SDK, under
`build-tools/<version>/`.

**1. Check that you have the right old key.** With the phone connected, both
commands must show the same SHA-256 (one with colons, one without):

```sh
adb pull "$(adb shell pm path space.vortexmc.sleeve | head -n 1 | cut -d: -f2 | tr -d '\r')" installed.apk
apksigner verify --print-certs installed.apk
keytool -list -v -keystore old.jks -alias test
```

A test build signed by `test-key.jks` has the alias `test` and the passwords
`sleeve-test`.

**2. Make the lineage**, in the repository's folder. `apksigner` asks for the
passwords. `release.jks` is the keystore that is in the `ANDROID_KEYSTORE_BASE64`
secret, and `NEW_ALIAS` is the value of `ANDROID_KEY_ALIAS`.

```sh
apksigner rotate --out release/signing-lineage \
  --old-signer --ks /path/to/old.jks --ks-key-alias test \
  --new-signer --ks /path/to/release.jks --ks-key-alias NEW_ALIAS
apksigner lineage --in release/signing-lineage --print-certs
```

The second command lists the old certificate and then the new one. This
repository is public, so check that the names in them hold nothing private.
Commit the file through a pull request.

**3. Give the release job the old key**:

```sh
base64 -w0 /path/to/old.jks | gh secret set ANDROID_OLD_KEYSTORE_BASE64 --repo PABLO-EXT0/Sleeve --env release
gh secret set ANDROID_OLD_KEYSTORE_PASSWORD --repo PABLO-EXT0/Sleeve --env release
gh secret set ANDROID_OLD_KEY_ALIAS --repo PABLO-EXT0/Sleeve --env release
gh secret set ANDROID_OLD_KEY_PASSWORD --repo PABLO-EXT0/Sleeve --env release
```

The lineage and these four secrets go together: the job stops if only one side
is there. Keep both for later releases too.

The signed APK then installs over the test build (by hand, once: the test build
can't update itself). Version 3 signing carries the new key and the hand-over,
for Android 9 and newer. Sleeve needs Android 11.

**If the old key is lost**, the test build has to be removed first. **Move every
photo out of the locked album before that**: removing Sleeve deletes them, along
with notes and the way back from edits.

## What the app does

It reads
`https://raw.githubusercontent.com/PABLO-EXT0/Sleeve/feed/latest.json` once a
day at most, and when asked. It offers only a higher `versionCode`, downloads the
APK, checks its SHA-256, package name, version and signing key, and hands it to
Android's installer, which asks the user. That is all it uses the internet for.

```json
{
  "version": "0.5.0",
  "versionCode": 5,
  "notes": "- ...",
  "pub_date": "2026-01-01T00:00:00Z",
  "certSha256": "<signing certificate>",
  "platforms": {
    "android-aarch64": {
      "url": "https://github.com/PABLO-EXT0/Sleeve/releases/download/sleeve-v0.5.0/Sleeve-0.5.0-android.apk",
      "signature": "<minisign signature of the APK>",
      "sha256": "<of the APK>"
    }
  }
}
```

Orbit reads this as a Tauri feed; the APK runs on every processor, whatever the
entry is called. `signature` is checked against [release/updater.pub](../release/updater.pub).

## GitHub settings

### Environment `release`

Required reviewers: the repository owner. **Allow administrators to bypass**:
off. Deployment branches: `main` only. The environment (never the repository)
holds `TAURI_SIGNING_PRIVATE_KEY`, `TAURI_SIGNING_PRIVATE_KEY_PASSWORD`,
`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
`ANDROID_KEY_PASSWORD`, `FEED_DEPLOY_KEY`, and the four `ANDROID_OLD_*` values if
there is a lineage. **Keep a copy of the keystore** somewhere safe: without it,
installed copies can't be updated.

### The `feed` branch

Never make it by hand. A ruleset on `feed` restricts creations, updates and
deletions and blocks force pushes, and only deploy keys may bypass it. The
deploy key with write access is `FEED_DEPLOY_KEY`; the ruleset lets **every**
write deploy key through, so never add another one. The job checks these before
it signs anything. To check by hand:

```sh
git ls-remote https://github.com/PABLO-EXT0/Sleeve.git refs/heads/feed   # nothing before the first release
gh api repos/PABLO-EXT0/Sleeve/rules/branches/feed --jq '.[].type'
gh repo deploy-key list --repo PABLO-EXT0/Sleeve
```

## Rules for agents

No agent may ever approve a `release` deployment, even where a sign-in would
allow it. Only the owner does, through **Review deployments**.
