# Astra Drives for BrailleSense 6 and 7

**You need an already rooted BrailleSense with working Magisk and an authorized ADB shell that can use root.** This is experimental software. You are responsible for rooting, backups and recovery. We accept no responsibility for damage or data loss. Please arrange root independently before trying Astra Drives. We don't provide rooting instructions, support or issue tracking for getting root, unlocking, flashing or recovering a device.

**A factory reset may leave files on the Selvas partition. Use the optional Astra Disk only as scratch space for non-sensitive, replaceable files. Never put confidential material or your only copy there.** Files may also disappear during servicing or a firmware update. Back up what you need, remove your files before handing the unit to anyone else and don't rely on factory reset for secure erasure. Leave plenty of space for the system. Scratch is off by default.

**BrailleSense 7 support is experimental and has not been tested on hardware.** Both models can try network places with the same APK and an explicit installer option. See [Testing on a BS7](#testing-on-a-bs7).

Astra Drives lets you open an SMB network folder in the BrailleSense File Manager. Save a place once, press Enter on it when you want to connect and then use your familiar braille commands. You can also browse the connected folder from Media Player or the file picker in Notepad.

**Thank you to [emassey0135](https://github.com/emassey0135) for creating the [unofficial BrailleSense SDK](https://github.com/emassey0135/braillesense-sdk).** Astra Drives would not have been possible without his work. The SDK gives this app its native braille display, keyboard, speech, menus and dialogs. The build requires the SDK and gets a pinned copy when you clone with submodules. [Switchboard](https://github.com/emassey0135/switchboard) is optional.

## What root makes possible

Suppose you want to play a whole album on a NAS. Connect its share, open Media Player, choose **Open folder** or **Add folder** and browse to **Flashdisk → AstraNetwork**. The player gets a directory it can scan. Notepad can browse the same place with **Open**. You don't have to copy each file onto Flashdisk first.

An ordinary Android app can speak SMB, browse files inside its own interface, or offer documents to apps that use [Android's system picker](https://developer.android.com/guide/topics/providers/document-provider). The built-in BrailleSense pickers use their own drive list and expect filesystem paths. An APK by itself can't put a mounted folder inside those apps' views of Flashdisk.

This is where Magisk helps. A small [startup script](https://topjohnwu.github.io/Magisk/guides.html#boot-scripts) starts a helper that watches for the relevant app launches. The Android app uses jCIFS for SMB. The helper uses FUSE to present files and attaches a view inside each supported app's mount namespace. The app handles sign-in. The root helper receives filesystem messages and has no SMB password field or network login code.

- Start in **Programs → Astra Drives**. This adds a Programs entry and folders under Flashdisk. The stock drive list stays unchanged.
- File Manager can write to a network place only if you choose **Allow changes** and the server permits it. Media Player, Notepad and Word Processor get read-only access. To edit, copy a file to Flashdisk, edit the copy and use File Manager to copy it back.
- On the BS6, the optional **Astra Disk** uses a separate local folder on the Selvas partition. File Manager can write there and Media Player gets a read-only view. This does not enlarge Android's data partition.
- Other apps may see an ordinary empty folder. Don't store local files in `AstraNetwork` or `AstraDisk`. A local file there can prevent the mount. Check that you're connected before copying or deleting anything.
- The installer doesn't patch a Selvas APK, flash an image, repartition storage or change your screen reader. The APK alone cannot provide the mounts.

## Before you build

- **BrailleSense 6** — Full-size 32-cell BrailleSense 6, model `H632B`, Android 12 API 31, arm64, primary user 0. The 20-cell Mini `H620B` is **untested** and requires explicit opt-in.
- **BrailleSense 7** — Experimental network places for the 32-cell `H732B` and 40-cell `H740B`, Android 15 API 35, arm64, primary user 0. We checked the H732B English build 85312 firmware. The H740B is assumed to use the same package names. Neither has had a live mount test.
- **On the device** — Working Magisk, `/dev/fuse`, the stock File Manager and Media Player, and USB debugging authorized for a computer you trust. Back up first. Make sure you can recover your device without help from this project.
- **On the computer** — Git, Python 3.10 or newer, JDK 21, Android SDK platform 37.0, Build Tools 36.0.0, platform-tools and NDK `27.3.13750724`. Android Studio's SDK Manager can install these. Set `JAVA_HOME` to the JDK and `ANDROID_HOME` to the Android SDK. The build uses the Gradle wrapper in the SDK submodule. No separate Gradle or Python packages are needed.
- **Network** — Use a trusted local Wi-Fi network with IPv4 and an SMB server on the same subnet. The app doesn't route shares over a VPN or the internet. You don't need a server to build.

Windows with PowerShell was used for development. The scripts also have Linux and macOS paths. Those hosts have not been tested here. If your interpreter is called `python3`, use that in place of `python` throughout.

## Build and install

Clone the repository with the required SDK. GitHub's source ZIP omits the submodule.

```sh
git clone --recurse-submodules https://github.com/tgeczy/sense6-astra-drives.git
cd sense6-astra-drives
```

If you already cloned without submodules, run `git submodule update --init --recursive` from the project directory. The build applies the BS6 changes to a generated SDK copy under `out`. Your SDK checkout stays unchanged.

### 1. Choose one build

**Recommended for most people** — Build from the pinned liblouis release. It includes all the tables used by the SDK and works without Switchboard.

```sh
python build.py
```

**Use your own liblouis sources** — Point at the source root containing `configure.ac`, `liblouis` and `tables`. This example assumes a sibling checkout. Version 3.40.0 was tested. Some Git checkouts need GNU m4 to generate the Dutch tables. If m4 is absent the builder can use the verified release's generated files when the templates match.

```sh
python build.py --liblouis ../liblouis
```

**Compact build for Switchboard users** — Supply a trusted, complete Switchboard APK that matches the version installed on your device. It must contain the arm64 SDK library and tables. This copies native code from the APK, so only use an APK you trust. The example assumes a file next to the project directory.

```sh
python build.py --switchboard ../Switchboard.apk
```

The compact build bundles US English and UEB. It can load other tables from the installed Switchboard package and checks their hashes against the build input. Missing or changed tables can cause a fallback to US English. Rebuild with a matching APK after changing Switchboard, or use the standalone build. Neither method requires switching screen readers.

On a BS6 only, for **optional scratch space**, add `--scratch` to your chosen build command and to both `check` and `install` below. Read the factory-reset warning first. For example, use `python build.py --scratch` for a standalone build with Astra Disk.

First builds need internet access. The script verifies downloaded jCIFS, SLF4J, Bouncy Castle and liblouis files, runs the JVM tests, compiles the two arm64 helpers and checks the APK's bundled tables and translation library. After all dependencies are cached, you can add `--offline`.

### 2. Check the device

Connect the awake, unlocked unit by USB. Wait for the normal menu and close open files. Run the read-only check before installing.

```sh
python device.py check
```

An existing Magisk setup may prompt to authorize the ADB shell. Only grant access on your trusted computer. If you have several devices attached, pass `--serial` followed by the ADB serial to every device command. The script pins each operation to one connection.

If the check fails, stop and read the reason. Don't force a conflicting folder, package or helper into place. A Mini can run the check without opting into installation.

### 3. Install and verify

For a **BS6**, run the following after a successful device check. BS7 testers should skip to [Testing on a BS7](#testing-on-a-bs7).

```sh
python device.py install
python device.py status
```

On an untested Mini, review the risks first and add `--allow-mini` to `install` only. If you built the scratch version, `install` also needs `--scratch`. There is no automatic reboot.

Expect **Worker ready** and **No active network mount**. Look under **Programs** in the main menu. If the launcher hasn't refreshed, restart normally once. Confirm that speech, braille navigation and File Manager work before opening a share.

The app is built as a non-debuggable APK signed with your local Android debug key for personal use. Keep that key private and preserve it for future updates. The repository contains no signing key or prebuilt APK. Installing someone else's copy may require uninstalling your current APK, which erases saved places.

### Testing on a BS7

Use the same recursive clone and build tools described above. **Start with a disposable, read-only test share.** Make sure the BS7 is already rooted independently. There is no need to edit a package name, patch the SDK by hand or use a separate branch.

```sh
python build.py
python device.py check
python device.py install --allow-bs7
python device.py status
```

Wait for each step to succeed. The check looks for the expected stock apps and File Manager activities. The explicit opt-in is required on each install or update. The BS7 menu offers **Network places** and **File Manager**. Use File Manager for local storage. The install rejects scratch builds, and the BS7 helper leaves the Selvas partition alone.

1. Open **Programs → Astra Drives → Network places**. Follow the [share setup](#connect-to-a-share) below with **Allow changes** off.
2. File Manager should focus **AstraNetwork** under **Flashdisk**. Press **Enter** to open it. If focus lands elsewhere, browse to **Flashdisk → AstraNetwork** directly. Try both a cold start and an already open File Manager.
3. Check the test files from Media Player and Notepad too. Run `python device.py status` while connected. It reports which running apps have a mount. A mount showing up does not prove that an app can open the files.
4. Close files, disconnect, and check that the mount goes away. Use `python device.py disable` to stop the helper if needed. See [removal instructions](#update-disable-or-remove) for cleanup.

A useful test report includes model, firmware build, whether the folder received focus, whether Enter opened it, which apps read files and what happened on disconnect. Omit share names, credentials, personal filenames and full logs. See [BS7 technical notes](DEVELOPMENT.md#braillesense-7-porting-notes) for the remaining unknowns.

## Connect to a share

1. Open **Programs → Astra Drives → Network places**.
2. Press **Tab**, **F3** or **Space with dots 4 and 5** to reach **Discover shares**, then press **Enter**. Discovery listens for DNS-SD and WS-Discovery announcements and checks saved guest servers. Some servers stay silent. You can add one under **Discovery servers** or choose **Add network place** directly.
3. Choose a result or type a network folder such as `server/Music`, `server/Music/Albums` or `\\server\Music`. Entering just a server name lets you choose or type the folder separately. Use computer braille when exact punctuation matters.
4. For a guest share leave **Anonymous access** checked. For a private share clear it and enter your user name and password when prompted. **Remember sign-in** is off by default. Use **Space** to toggle checkboxes.
5. Leave **Allow changes** off for your first test. Give the place a name, save it and choose **Open now**. On a BS6, File Manager opens **AstraNetwork**. On a BS7, press **Enter** if the folder is selected. Try reading a disposable file before enabling any writes.
6. In the saved list, use **Space with dot 1** or **Space with dot 4** to move and **Enter** to reopen a place. **Enter with I** opens its actions. **Space with D** removes the shortcut. **Network help** lists commands.
7. Close any open files and finish transfers before choosing **Disconnect** in Network places. Removing a shortcut does not delete server files. Deleting a file in a writable share **does** affect the server.

Only one share is connected at a time. Saved places never reconnect at boot or on joining Wi-Fi. Losing Wi-Fi or restarting ends the mount. The helper also listens for access-point changes where supported. Roaming isn't verified on every network, so disconnect before changing networks. Reopen a saved place to reconnect.

### Protocols and privacy

- Normal connections negotiate SMB 2.0.2 through 3.1.1. They never fall back to SMB 1 automatically. Sign-in requires signing. Signing and encryption are [different protections](https://learn.microsoft.com/en-us/windows-server/storage/file-server/smb-security). Don't assume the file contents are encrypted in transit.
- **Legacy SMB 1** is an explicit guest-only, read-only option for older servers. Avoid it when SMB 2 or 3 is available. Guest access cannot establish the server's identity. Never enter credentials for a server you don't trust.
- If you enable **Remember sign-in**, the app protects the user name and password with AES-GCM using [Android Keystore](https://developer.android.com/privacy-and-security/keystore). Place names, server names and paths remain in app preferences. Root access or a compromised unit can expose data. Use a limited account.
- This is a network filesystem. An interrupted write can leave a partial file. Keep backups, use **copy** before **move** and verify important transfers.

## Update, disable or remove

For an update, disconnect any share and close open files. Pull the new source, run `git submodule update --init --recursive`, rebuild with your chosen flags and rerun `check` and `install`. Install the matching APK and helpers together. An APK change or a different package owner can cause the helper to stop until you reinstall.

- `python device.py status` reports worker, mount and scratch state.
- `python device.py disconnect` ends the network mount if the UI isn't available. Close open files first.
- `python device.py disable` stops the helper, detaches its views and prevents startup on the next boot.
- `python device.py enable` restarts a previously disabled helper.
- `python device.py remove` removes the startup entry and known helper files. It leaves the app, saved places, Flashdisk folders and scratch files alone.
- To erase the app and its saved places as well, run `adb uninstall com.extra.han.astradrives` **after removing the helper**. This does not erase the Selvas scratch folder or any remote files.

To clear scratch files, open **Astra Disk** while the scratch helper is still enabled. Back up anything you need and remove only your files there. Disable or remove the helper afterward. An empty folder seen in another app or after disabling the helper tells you nothing about the contents of the Selvas partition.

## Troubleshooting and scope

- **No SDK or wrong revision** — Run `git submodule update --init --recursive`. The local SDK patch targets the pinned revision.
- **No network results** — Confirm the same Wi-Fi subnet and try a direct server/share path. Discovery cannot force a server to list its shares.
- **Connected but no files** — Reopen the place from Astra Drives. Check `python device.py status`. Close stale picker windows and try File Manager first. Avoid saving files to a disconnected mount point.
- **A folder is busy** — Disconnect, close files and inspect any existing local folder. Move your own local files somewhere safe. The helper refuses to hide a nonempty folder.
- **Worker fails to start** — Check the model, app versions and the root-only `/data/adb/astradrives/last.log`. After an interrupted install, leave your files alone, reconnect and retry with the same build. If necessary, disable the helper and restart normally.
- **Before firmware work or servicing** — Back up, disconnect and remove the helper. Assume package IDs and mount layouts can change. A factory reset is not a cleanup tool for the Selvas partition.

The original implementation was exercised on an H632B with Magisk 31.1, including guest file operations, playback, the stock pickers and disconnect on Wi-Fi loss. The portable installer has separate simulated lifecycle tests. The Mini, both BS7 models and live access-point roaming still need hardware testing.

For reproducible **Astra Drives** problems on an already rooted device, include the model, Android version, build option, action and sanitized error. Keep private addresses, names, credentials and raw device logs out of public issues. For testing and the on-device layout, see [development notes](DEVELOPMENT.md).

## License

Original Astra Drives code is available under the [MIT License](LICENSE). The SDK and dependencies retain their own licenses. See [third-party notices](NOTICE.md). This is an independent project with no affiliation with or support from HIMS or Selvas.
