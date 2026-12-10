---
status: accepted
---

# On-device, best-effort Actor Recognition with OpenCV

Actor Recognition runs entirely on the device: YuNet (2023mar) finds faces and SFace (2021dec, int8) embeds them, both executed by OpenCV 4.12 (`FaceDetectorYN` / `FaceRecognizerSF`, DNN backend), and each face is matched by cosine similarity against portraits of the title's TMDB cast. The models are downloaded on first use, pinned by size and SHA-256, not bundled. It is best-effort: when the device is too slow, the frame is black (HDR, Dolby Vision, secure surfaces) or the models are missing, InSight shows the TMDB cast without marking who is on screen, and playback is never affected.

The spike (`.scratch/insight/issues/01-recognition-spike.md`) settled it on the Chromecast with Google TV 4K: up to 5 faces in 1.33–1.41 s per sample with 4 threads, +52 MB while sampling, no dropped frames, and the lead recognized in 3 of 3 titles with no false positives.

## Considered Options

- **Cloud recognition API** (celebrity recognition services): no on-device cost, but it sends frames of what the user watches to a third party, costs money per frame, and adds network latency to a panel that samples every 1.5 s.
- **ML Kit**: its face detection runs well on Android TV, but it has no face recognition or embeddings, so it can't say *who* a face is. It would replace only YuNet, the cheap part.
- **Bundling the models in the APK**: ~10 MB (SFace int8 is 9.9 MB, YuNet 0.2 MB) shipped to every install, including users who never open InSight. Downloading on demand follows the existing audio-sync ASR models (`AsrModelFiles.kt`).
- **`onnxruntime-android`**: can't coexist with sherpa-onnx, which already ships its own `libonnxruntime.so` at a different symbol version; whichever copy wins the merge breaks the other.
- **Thin JNI over sherpa's ONNX Runtime**: ~100 KB instead of OpenCV's ~15.6 MB on the 32-bit APK (~23.5 MB on arm64), but it needs a CMake target, our own YuNet decoding and NMS, and it couples Actor Recognition to sherpa keeping its runtime. Chosen against because this build is personal and APK size doesn't matter; it stays the way out if it ever does, since models, alignment and matching wouldn't change.
- **LiteRT**: requires converting both models to `.tflite`, and int8 SFace doesn't convert cleanly.

## Consequences

- OpenCV runs with **4 threads**. With its default 2, five faces take ~1.7 s and miss the 1.5 s budget.
- **Zero cost while not in use**: models load only when InSight opens with "Recognize actors" on, and are freed when it closes or idles; nothing samples in the background.
- OpenCV's Java wrappers free their native memory only in `finalize()` and have no `release()`, so freeing the models means dropping every reference and forcing finalization. Otherwise every reload stacks another set of models in native memory.
- int8 SFace scores up to ~0.05 cosine below fp32 but never flipped a verdict, so fp32 (38.7 MB, twice the embedding time) isn't offered.
- The spike only verified ExoPlayer with SDR content. mpv capture, HDR/Dolby Vision black-frame detection and the Chromecast HD are untested; best-effort covers them by falling back to the cast list.
