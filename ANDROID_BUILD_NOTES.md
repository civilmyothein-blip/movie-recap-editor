# Android APK (on-device FFmpeg, no backend)

Subtitle burning runs entirely on the phone. There is NO server and NO API URL.

- Native plugin: `plugins/ffmpeg-render/` (Capacitor plugin, Java)
  - FFmpegKit maintained fork `dev.ffmpegkit-maintained:ffmpeg-kit-full-gpl:6.0.3`
    (libass for ASS subtitle burn + libx264). GPL-3.0.
  - Video picked in the UI is copied into app storage in 1 MB base64 chunks.
  - Render progress comes from FFmpeg statistics vs probed duration.
  - Finished video is saved to Gallery `Movies/MovieRecap` (MediaStore),
    or shared via FileProvider.
- Frontend `frontend/assets/js/api.js` keeps the old API surface
  (uploadVideo/uploadSrt/processSubtitle/renderVideo/getRenderStatus)
  but implements it on-device; SRT -> ASS conversion happens in JS.
- The `backend/` folder is legacy and no longer used by the app.

## Build
GitHub Actions `.github/workflows/build-apk.yml`: Node 20, Java 21,
`npm install`, `npx cap add android` (if needed), `cap sync`,
`./gradlew assembleDebug`, release `v1.0.0-apk` (`MovieRecap.apk`).
APK will be large (FFmpegKit full-gpl native libs, tens of MB).
