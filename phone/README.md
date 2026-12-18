# LeanCast for Android phones

A native Android sender for the LeanCast TV receiver. The TV application stays
in `app/`; this independent application is in `phone/`.

## Use

1. Install the phone APK on Android 8.0 or newer.
2. Allow photo and video access. The app displays both in one chronological grid,
   with the newest items first. There is no media import step.
   Tap **全部媒体 ▾** at the top left to open the in-app album overview.
   Two-column tiles show a cover, name, item count, and directory path. Select an
   album to view its mixed photo/video grid, or choose the **全部媒体** tile.
3. Open LeanCast on the TV and connect both devices to the same local network.
4. Tap **连接电视** and choose the receiver. Tap any thumbnail to cast immediately.
   If a thumbnail is tapped before connecting, choosing the TV casts that item.
5. During casting, a compact bottom bar provides previous/next, video pause/resume,
    stop, and an **自动播放** switch. The grid remains available for switching media.

Videos have a centered white play triangle on a translucent dark circle. It is a
visual marker, not a separate button: tapping anywhere on the thumbnail casts it.

The first selection is sent immediately. Rapid selections are limited to one
send per 150 ms, with only the latest selection retained between sends. A busy
control request can delay it further. Stop, source changes, and leaving the app
discard unsent selections; active playback continues when the app is backgrounded.
This does not cancel an image transfer that has already started.

If discovery is blocked, choose **输入地址** in the device dialog and enter the IP
and port displayed on the TV, for example `192.168.1.20:49152`. For a third-party
receiver with a different description path, enter its full device description URL.

The album overview lists media directories by item count, with the newest media
as each cover. Back returns to the current media without changing TV playback.
The overflow menu provides refresh, media permission management, manual TV address
entry, and **打开其他目录…** for directories outside the indexed media library.
**电视地址** shows the selected receiver and pre-fills its saved device description
URL. The last selected receiver and media source are remembered.

Automatic playback is off by default. Enable it in the bottom bar to display each
photo for five seconds after the TV reports it as playing, then advance. Videos
advance after natural completion, detected within the three-second polling interval.
The queue continues through MediaStore pages and stops at the last item without
looping. Browsing another album does not replace the queue until an item is cast.
Manual selection starts the timer again for the new item. Automatic playback
continues in the foreground service when the phone app is backgrounded.

Video completion detection requires LeanCast TV 0.3.9 or newer, which preserves
completed duration and position after natural playback ends. Manual stop and player
errors clear them instead. Fractional seconds keep sub-second clips distinct from
manual stops. Stop, a changed TV media URL, or a status request failure
disables automatic playback. Pausing suspends photo advancement.

Choose **更多 → 断开电视** to stop casting, turn off automatic playback, and clear the
selected and remembered receiver. **停止** ends playback but keeps the receiver
selected. A disconnect requested during a control operation completes after that
operation finishes.

During device discovery, the cast button says **查找中…**, is dimmed, and cannot
be tapped again. It returns to the device name or **连接电视** when discovery ends.

## Media access and layout

The app requests `READ_EXTERNAL_STORAGE` on Android 8–12 and the image/video
permissions together on Android 13 and newer. Android 14's selected-media access
is supported: only authorized items appear, and access can be changed from the
menu. Denied permission shows an authorization/settings action instead of opening
a media picker. The complete library contains only media indexed by MediaStore.

The normal album overview groups authorized MediaStore entries by directory, not
by media type. Private or cloud albums that the gallery app does not expose through
MediaStore do not appear. Android 14's partial access also limits album counts.

The secondary **打开其他目录…** action uses `ACTION_OPEN_DOCUMENT_TREE`.
Its tree grants read access independently of whole-library permissions.
Only direct children are listed; subfolders are not scanned recursively. Files
excluded from MediaStore can still appear through a granted document provider.
Empty files, files of unknown size, and virtual documents requiring conversion
are excluded. Download cloud-only files locally if they cannot be read directly.
Canceling the picker keeps the current source. Old folder grants are released
without revoking the currently selected or currently casting tree.

Android 11 and newer restrict tree selection for storage roots, the Download
root, and Android/data and Android/obb. These are system restrictions. The picker
appearance depends on the device's system file manager.

The media grid fills the available window height. Only the standard toolbar and
active playback controls use their content height. System bar and display cutout
insets are applied over a white window background. There is no large header,
TV illustration, fixed-height media preview, or cast confirmation button.

MediaStore pages contain up to 96 items. Pagination uses both timestamp and ID
so captures added in the same second are not skipped. A selected document folder
is enumerated once in the background and sorted by modification time, without
loading file contents. Grid cells are recycled; thumbnail work is bounded and
canceled on reuse, with a 12 MiB bitmap cache.

## Local streaming

The phone serves the active file under a random temporary LAN URL. HTTP byte
ranges allow video seeking. Files are not uploaded, transcoded, or copied into
app storage. Format support depends on the TV decoder. HTTP is not encrypted,
so use a trusted local network.

Video sessions and automatic playback keep a partial wake lock so the phone can serve media with its
screen off. Stop casting when finished. A foreground notification provides a stop
action outside the app. On Android 13 and newer, denying notification permission
does not block casting, but stopping requires returning to the app.

Force-stopping the app, losing the network, permission revocation, and vendor
battery restrictions can interrupt playback.

## Build and checks

Use JDK 17 and Android SDK platform 34:

```bash
./gradlew :phone:testDebugUnitTest :phone:assembleDebug
```

APK: `phone/build/outputs/apk/debug/phone-debug.apk`.

Unit tests cover SSDP parsing, LAN address validation, DIDL/SOAP escaping, video
byte ranges, and media permission boundaries. UI and device integration require
real-device testing.
