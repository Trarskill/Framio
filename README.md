# Framio — minimalist video stream from Android

Framio transmits video from a smartphone camera to a PC over a local network via Wi‑Fi or USB Tethering. The app uses Camera2, ImageReader, JPEG, FrameBuffer, NanoHTTPD, and MJPEG without local preview.

## Features

- target frame rate of 24 FPS and current JPEG quality;
- Wi‑Fi and USB Tethering modes;
- HTTP server on port `8080`;
- routes `/`, `/video`, and `/snapshot`;
- the server address is determined dynamically by the active IPv4 interface.

## Wi‑Fi

1. Connect the smartphone and PC to the same Wi‑Fi network.
2. Open Framio and select **Wi‑Fi**.
3. Tap **Start streaming**.
4. Open the address shown in the app in your PC's browser.

## USB Tethering

1. Install `Framio.apk`.
2. Connect the smartphone to the PC via a USB cable.
3. Activate **USB modem / USB Tethering** in Android settings.
4. Open Framio and select **USB tethering**.
5. Tap **Refresh connection** if the address has not been determined yet.
6. Tap **Start streaming**.
7. Open the address displayed by the app in your PC's browser.


## Permissions

Only `CAMERA`, `INTERNET`, and `ACCESS_NETWORK_STATE` are used.

## HTTP routes

- `GET /` — web interface from `assets/index.html`;
- `GET /video` — MJPEG stream;
- `GET /snapshot` — latest JPEG frame.

