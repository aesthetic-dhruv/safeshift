# SafeShift

**OTG backup. Restore after reset.**

SafeShift lets a phone repair shop back up a customer phone onto the shop phone over an OTG cable, reset the customer phone, and then restore the files over the same cable. No root, no internet, no account.

- App name: **SafeShift**
- Package: `com.raj.safeshift`
- Version: **1.1.0**
- Created by: **Raj Chauhan**
- Download: [Nightly APK (SafeShift.apk)](https://github.com/aesthetic-dhruv/safeshift/releases/download/nightly/SafeShift.apk)

## Design

Version 1.1.0 uses the SafeShift light design system: high-contrast `#F9F9FB` background, white cards with hairline borders, crimson `#93000B` / `#B91C1C` primary pill actions, ink `#1E293B` secondary actions, and monospace technical numbers. Screens: Home with Device Status, Create Backup with categories, Backup Progress ring, Backup Complete summary, Restore list, Restore Progress, Restore Complete with Delete Backup, and Settings and Info.

## How it works

1. Connect the customer phone to the shop phone with an OTG cable. An OTG pendrive or memory card also works.
2. Unlock the customer phone and allow **File Transfer / Transfer files**.
3. In SafeShift, tap **Create Backup**, enter the customer name, and choose the categories: Photos, Videos, Documents, Downloads, WhatsApp Media.
4. The Android system folder picker opens. Select the customer phone storage (it appears as an MTP device) or the pendrive.
5. SafeShift scans the storage, then copies matching files with a live progress ring, file counts, copied size, speed and time remaining. `DCIM`, `Pictures`, `Movies`, `Download`, `Documents` and WhatsApp Media are all covered because the whole storage tree is scanned.
6. The backup is saved on the shop phone at (the exact path is shown in Settings and Info):
   `Android/data/com.raj.safeshift/files/SafeShift/<customer-name>-<date-time>/`
   Each backup contains `manifest.txt` and `manifest.json` with the date, file count, total size, and skipped/failed counts.
7. After the reset, connect the customer phone again, unlock it, and allow File Transfer.
8. Tap **Restore Backup**, select the saved backup (or choose a backup folder from a pendrive), then select the customer phone storage in the picker. Files are restored with their folder structure preserved. Files that already exist are **skipped, never overwritten**.
9. When the restore is complete, use **Delete Backup** and delete the backup **in front of the customer**.

## Honest limits

- **Photos, videos, documents and files are backed up. App data and WhatsApp chats are not included.** Without root, no normal app can copy another app's private data. Check the WhatsApp backup (Google Drive or local) separately before resetting.
- Contacts are not backed up directly. Export a `.vcf` contacts file on the customer phone first; it will be copied as a document.
- There is **no PIN and no encryption** yet. Backups are plain files on the shop phone, so delete each backup in front of the customer as soon as the work is done.
- Whether the customer phone appears in the picker depends on that phone: it must be unlocked, File Transfer must be allowed, and some phones need the USB mode changed manually. Test on each phone model.
- `Android/data`, `Android/obb`, caches and hidden system folders are skipped on purpose.
- Large files are copied by streaming, with no small size limit, but the shop phone needs enough free space (shown in Device Status).

## Privacy

- Works fully offline. No data leaves the phones. No account, no analytics; the app does not even declare the internet permission.
- No broad storage permission. All file access goes through the Android system folder picker (Storage Access Framework): the app can only access the storage the user selects.
- **Customer permission is required.** Only back up a customer phone with the customer's knowledge and consent, and delete the backup in front of the customer afterwards.

## Install

1. Download `SafeShift.apk` from the link above (or open the `nightly` release on GitHub).
2. Tap the APK. If Android asks, allow installs from the browser or files app.
3. Open SafeShift and first run a small test backup and restore with a spare phone or pendrive.

## Build

GitHub Actions (`.github/workflows/safeshift-nightly.yml`) builds `assembleDebug` with JDK 17 on every push to `main` and publishes/updates the `nightly` prerelease with `SafeShift.apk`. The app is Kotlin with a single `MainActivity` and one small dependency (`androidx.documentfile`).

## Roadmap

- Direct contacts backup with permission, plus `.vcf` import guidance
- PIN / encryption for saved backups
- Per-category counts and sizes shown before copying starts
- Bundled Space Grotesk / Commissioner fonts and Material icon set
