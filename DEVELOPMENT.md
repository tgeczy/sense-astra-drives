# Working on Astra Drives

Read the [root and storage warnings](README.md) first. Use a local build for development. Don't commit build outputs, personal mount settings, APKs, signing keys, network names or device logs.

## Layout

- `app/src/main/kotlin` contains the Programs menu, network discovery, saved places, sign-in and the foreground service for an active connection.
- `app/src/main/java` handles SMB, path validation, and the supported FUSE operations. The app sends filesystem responses over a local socket. The app checks for a root peer and the relay checks the expected app UID and process.
- `native/netmount.c` relays FUSE traffic for one share. The relay listens for Wi-Fi association changes while connected. Android network callbacks also watch for a changed interface, address or gateway. The relay exits when its connection to the app closes.
- `native/mount.c` is the separate, optional Selvas bind-mount helper. It checks the block device, owners and mount target and refuses to cover local files.
- `helper` contains the Magisk entry point, event listener and management functions. The worker filters process-start and resume events and checks the requested activity against the foreground app. Only fixed destinations are available. Neither a share path nor a password is a shell command.
- `build.py` gets verified source and library inputs, prepares the SDK, runs the JVM tests and builds an APK and two native helpers. `out/install.json` records SHA-256 checksums for the files that belong together. These checks detect accidental mismatches. They do not authenticate someone else's checkout or APK.
- `device.py` checks a pre-rooted device and installs a matched build. It uses `adb install` for the app and the authorized Magisk shell for a fixed set of files. It never installs Magisk or writes a boot or system image.

## On the device

These are Android paths. No computer-specific location is required by the project.

| Location | Purpose |
| --- | --- |
| `com.extra.han.astradrives` | Programs app, private preferences and translation cache |
| `/data/adb/service.d/92-astradrives.sh` | Starts the worker after boot |
| `/data/adb/astradrives` | Root-owned helpers, package IDs, checksums, status and helper logs |
| `/data/adb/astradrives/.network` | Temporary FUSE mount for the connected place |
| `/storage/emulated/0/AstraNetwork` | Network view inside supported applications |
| `/mnt/selvas/AstraDisk` | Optional scratch files, possibly retained across a factory reset |
| `/storage/emulated/0/AstraDisk` | Optional scratch view in File Manager and Media Player |

The installer identifies the expected Android packages for user 0 and checks the data directory owners. The helper rechecks package identity before joining a mount namespace. Stock package names matter. An installed APK with a different checksum, a conflicting startup entry or an unexpected owner can stop setup. Don't work around this by copying UIDs from another device.

**Scratch files are outside the application's data directory.** The selected app views are a convenience, not a confidentiality boundary against other privileged software. Removal leaves scratch contents intact. A firmware update might delete them or change the filesystem layout.

## Building and testing without a device

Use the [build prerequisites](README.md#before-you-build) and the recursive Git checkout. Run from the project root.

```sh
python -m unittest discover -s tests
python build.py --test-only
python build.py
```

The Python tests simulate ADB selection and failures. The shell lifecycle tests run with fake binaries inside a temporary directory and mock Android services and mount operations. They use Bash and standard Unix tools. On Windows set `ASTRA_TEST_BASH` to the Git Bash executable to include those tests. Without Bash they are skipped. None of these tests requires a device or root.

`--test-only` runs the JVM path and FUSE checks using the JDK and verified Maven dependencies. A full build also runs those checks. To compare the table modes, repeat the build with `--switchboard` and `--liblouis` separately. Each full build replaces `out/install.json` and the installable files in `out`. The build never connects to ADB.

To change the pinned SDK, update the gitlink and the revision in `build.py` together. Review the SDK's license and notices and rebase the patch on its `src/main` tree. The build exports the pinned tree into a temporary directory and applies `sdk/bs6.patch` there. Working tree edits inside the submodule have no effect on the exported sources.

## Hardware checks for a new firmware or model

1. Back up first. Run `python device.py check`. Start with a standalone build without scratch. Check Programs, speech, braille output, routing keys, navigation and return to the main menu.
2. Open a test share with **Allow changes** off. Verify that listing and reading work and that editing fails. Test **Open folder** in Media Player and **Open** in Notepad.
3. On a disposable writable share you control, test copying and renaming one small file and deleting only that file. Confirm the server contents independently. Don't use irreplaceable files for a write test.
4. Close files, disconnect and check `python device.py status`. Connect again and test Wi-Fi loss with no transfers in progress. Restoring Wi-Fi should leave the place disconnected. A normal restart should also leave it disconnected.
5. If you explicitly opted into scratch, test one replaceable file. Remove it through Astra Disk while the helper is active. Test disable and enable. Removing the helper must leave unrelated files alone.

Report the results separately for the device, firmware, table mode and features tested. Do not infer Mini support from a successful build.

## BrailleSense 7 porting notes

**The installer currently refuses BS7 devices.** These observations come from the 32-cell H732B English firmware, build 85312, Android 15 API 35. We have no hardware results for either BS7 model. Check the 40-cell H740B independently.

The [pinned BrailleSense SDK](https://github.com/emassey0135/braillesense-sdk/tree/6b4b028bbd494919d5f20e2f4243017de4ffc6cc) already targets the 7. The local settings patch keeps its BS7 provider for other models. The SMB client and braille UI are good candidates for reuse. The H732B kernel configuration includes FUSE and namespaces. Those options alone don't establish permission to mount anything inside a stock app.

| Client | BS6 package | Observed H732B package |
| --- | --- | --- |
| File Manager | `com.jawon.han.filemanager` | `com.selvashc.filemanager` |
| Media Player | `com.jawon.han.media.player` | `com.selvashc.media.player` |
| Notepad | `com.selvashc.han.hannotepad` | `com.selvashc.notepad` |
| Word Processor | `com.selvas.office.word` | `com.selvashc.office.word` |

1. Keep the package names consistent across manifest queries, `MainActivity`, `ShareService`, `helper/common.sh` and `native/identities.h`. Preserve the package owner, peer and namespace checks. A model allowlist change alone leaves the wrong clients selected.
2. The H732B File Manager exports `RootActivity` and `picker.PickerActivity`. The BS6 helper calls `DiskListActivity` and `FileListActivity` with `parent_path`. In the H732B build, `RootActivity` checks an existing `search_file` path, opens its parent and focuses the item. Test whether it can focus the mounted folder for the user to open with Enter. The separate picker returns a selection to its caller. Test cold launch, an already open File Manager, and each client's own Open dialog.
3. Start with a disposable **read-only network place** on an independently rooted test unit. Confirm the Android 15 event log format, foreground activity checks, app process names, mount propagation, SELinux access and disconnect behavior. Verify the same folder is visible in each intended client and absent from unrelated apps. Check notification and foreground-service behavior on hardware.
4. Leave scratch off. The firmware's init rules mount and unmount the Selvas volume on changes to `sys.selvas.mount`. We haven't established when the volume is available or whether vendor tools expect exclusive use. Never force it to stay mounted for a porting test. The [storage warnings](README.md) still apply.
