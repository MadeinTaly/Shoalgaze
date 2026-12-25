<p align="center"><img src="app/src/main/assets/icon-192.png" width="120" alt="Shoalgaze logo"></p>

# Shoalgaze

**Created by [MadeinTaly](https://github.com/MadeinTaly)** · Copyright © 2026 MadeinTaly · [AGPL-3.0](LICENSE)

Point a USB PTZ camera at your aquariums and watch your fish from any browser. Shoalgaze turns an
Android device with a USB host port into a camera server that finds the tanks in the room, follows
the fish you tap and keeps a roll call of who lives where.

<p align="center"><img src="docs/live.png" width="760" alt="Full screen view of a reef tank in the evening, with the camera controls around it"></p>
<p align="center">
<img src="docs/roll-call.png" width="230" alt="Roll call of a reef tank on a phone: a photo for each fish and one marked as not seen">
<img src="docs/discus.jpg" width="520" alt="Five discus and small tetras seen by the camera">
</p>

Real tanks, seen by the camera used for development.

- **Live video**: hardware H.265 or H.264 decoded in the browser, MJPEG as a fallback, bitrate that
  adapts to each viewer.
- **Lit by your tank**: the page is water, drawn in WebGL and coloured by what the camera sees. A 3D shoal of
  tropical fish circles the joystick and turns the way you push. Six shoals to choose from, day and night themes.
- **The video stays whole**: in full screen, or on a phone held
  sideways, the controls fade after five seconds and only the camera is left.
- **Pan, tilt, zoom**: joystick, pinch, tap to center, saved positions with an automatic tour.
- **Follow a subject**: tap it and the camera keeps it framed (Rockchip NPU required).
- **Tanks and roll call** *(experimental)*: finds the tanks by the movement of the fish, then keeps a
  list with a name and the best photos of each one: a cover, both sides and the front. Schools of small
  fish are counted as a group. Fish hidden behind rocks stay on the list as not seen.
- **Always on**: starts at boot, reopens the camera when it drops, stops when nobody is watching.
- **Permissions per user**, when you put it behind a proxy with login. Any provider works.

The interface is in Italian.

## What you need

- Android 7 or later on ARM, with USB host. Developed on an H96 Max V56 TV box (RK3566, Android 12).
- A UVC camera. Developed with a motorized one that reports itself as `045e:8888 USB3.0 FULL HD PTZ`.
- A Rockchip NPU for following and for the fish detector. Without it, video and camera control still work.

## Build

Linux, or Windows with Git Bash. JDK 17 or later, and the Android SDK with `platforms;android-34`,
`build-tools;34.0.0`, `ndk;26.1.10909125`, `cmake;3.22.1` and `platform-tools`.

```bash
./build.sh                 # builds app/build/outputs/apk/debug/app-debug.apk
./build.sh 192.168.1.50    # builds, installs over network adb and starts it
```

The first run downloads and patches libusb, libuvc and the Rockchip runtime. Then open
`http://<device-ip>:8080`.

## The fish detector is not included

The roll call works best with a fish detection network, which is not distributed here because its
weights have no clear license. Without it the app relies on movement alone. To use your own, convert a single-class YOLO11
detector (320 × 320, int8) with RKNN Toolkit 2.3.2 and save it as `app/src/main/assets/fish.rknn`
before building.

## Remote access

By default the app answers only on the local network, where everyone is an administrator. Requests
that come through a proxy or from a public address are refused.

To reach it from outside, use a reverse proxy or tunnel **with login**, such as Cloudflare Access,
Authelia or oauth2-proxy, and tell the app which header carries the user's email. Copy
[`local.properties.example`](local.properties.example) to `local.properties`: it lists the settings,
with examples for each of them. That file is never committed, so your credentials stay with you.

The proxy must always overwrite that header, and port 8080 must never be exposed directly.

## License and credit

Copyright © 2026 **MadeinTaly**. Free software under the
[GNU Affero General Public License, version 3](LICENSE).

- You may use, change and sell it.
- If you distribute it, or let people use a modified version over a network, you must give them the
  complete source code under the same license.
- As an additional term (section 7(b)), you must keep the author credit in the page and in this
  repository:

> Shoalgaze by [MadeinTaly](https://github.com/MadeinTaly) · https://github.com/MadeinTaly/Shoalgaze

If you changed something, say so. The full terms and the third-party notices are in [NOTICE](NOTICE).
