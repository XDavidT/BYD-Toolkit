# BYD Toolkit

Tools for BYD DiLink 3/4 head units (built for a Seal U). Home is a display-only vehicle dashboard fed by `daemon/VehicleDaemon.java` (bydauto getters via reflection, own process on 127.0.0.1:47332, report dump). First tool: a dashcam that records the 360 camera strip
as a 2x2 mosaic MP4 in fixed clips, with a burned-in date/time + GPS stamp, impact/hard-brake clip lock,
storage limit as a share of the car's storage, a floating recording dot, and a gallery with per-camera full screen
and export. Network use: only the user's own Cloudflare R2 bucket, when they tap Share (SigV4 upload + presigned link + QR, `R2Client.java`, `Share.java`, ZXing core 3.5.3 in `libs/`).

- `daemon/RecorderDaemon.java`: shell-user daemon (app_process). AVMCamera -> SurfaceTexture -> GL mosaic + stamp
  (`PixelFont`, own bitmap font, no system fonts) -> MediaCodec H.264 -> MediaMuxer clips. Control port 127.0.0.1:47331.
- `AdbClient.java`: minimal ADB client for the head unit's own adbd, used only to launch the daemon.
- `RecorderService.java`: foreground service, ACC on/off, accelerometer events, GPS fixes to the daemon, floating dot.
- `MainActivity` (home), `GalleryActivity`, `PlayerActivity`, `SettingsActivity`, `Ui` (design helpers).

Camera approach follows OverDrive (MIT, github.com/yash-srivastava/Overdrive-release); no OverDrive code is copied.
Build: `./build.sh`. Install guide (Hebrew): `INSTALL-he.md`.

## Updates
`Updater.java` reads the latest GitHub Release of this repo on start and ignition (at most every 6 h, can be turned off),
downloads its APK, checks package name, version and that it is signed with the same key as the installed app,
and installs it with `pm install` through the head unit's ADB. The new version then replaces the background
processes from the old one (`daemon/Proto.VERSION`).

The signing key is not in this repo (`keystore/` is ignored). `build.sh` needs `keystore/bydtoolkit.jks` to sign;
releases are built and signed outside the repo.
