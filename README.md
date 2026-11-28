# Match Coach — post-match analysis for BGMI (Galaxy S25 Ultra)

A stand-alone Android app that analyses **recordings** of your matches and training-ground sprays
after you've played. It never runs inside the match, never reads or modifies the game, and shows
no enemy information while you play.

## Features

| Area | What it does |
|---|---|
| **Match analysis** | Loads a screen recording, samples it at 2–60 fps, runs a YOLO detector (ONNX Runtime Mobile) on each frame, tracks players across frames (IDs, direction of movement), and measures where your crosshair (screen centre) sat relative to the nearest player's head. |
| **Long-range detection** | Full-frame, Tiled 2×2 + full, and Tiled 3×2 + full modes (overlapping crops merged with NMS + containment suppression) so small, distant players get more pixels. |
| **Head regions** | Uses a `head` class from the model when there is one; otherwise estimates the head from the body box and marks it as *estimated*. |
| **Frame viewer** | Scrub through the analysed recording with boxes, tracking IDs, confidence, coordinates, direction and the crosshair drawn on top. |
| **Recoil / spray analysis** | Measures camera motion during a spray clip (block matching on textured patches), giving net climb, sideways drift, shake, a control score, a path plot and practice tips. Weapon comparison across sessions. |
| **Models** | Bundled starter model (YOLOv8n COCO "person"), import your own `.onnx` + labels, choose CPU / XNNPACK / NNAPI. |
| **Benchmark** | Measured on the phone: load time, mean/p50/p90 latency per backend, preprocessing cost, frames/s estimates per mode. |
| **Floating monitor** | Movable panel: battery, battery temperature, thermal state + headroom, refresh rate, free RAM, progress of a running analysis (stop / minimise / close). |
| **Thermal-aware scheduling** | Analysis slows itself down when the phone reports Moderate/Severe thermal status. |

## Install

1. Download `MatchCoach.apk` from the latest **Match Coach** release (or `apk/` on the `bgmi-coach` branch).
2. Open it on the phone and allow "Install unknown apps" for your browser/files app.
3. In the app: **Monitor → Grant permission** if you want the floating panel.

## Typical workflow

1. Record a match with Samsung's screen recorder / Game Booster (1440p or 1080p, 30–60 fps).
2. **Analyze** → choose the recording → pick sample rate and mode → *Start analysis*. It keeps running with the screen off.
3. **Sessions** → open the result: summary, crosshair stats, recommendations, frame viewer, detection history.
4. For recoil: spray a full magazine at a textured wall in the training ground, record it, then **Recoil** → choose clip, set start/end seconds, weapon → *Analyse spray*.

## Better accuracy: train your own model

The starter model is a generic COCO person detector; it finds human-shaped characters but is not
trained on BGMI graphics. For real accuracy, label a few hundred screenshots from your own
recordings (`enemy`, `head`) and run `training/train.py` — it exports an ONNX file you import in
**Models**. Larger `--imgsz` (960–1280) helps distant players but costs speed; benchmark it.

## Known limitations

- Weapon is chosen manually; there is no automatic weapon recognition.
- Recoil measures *net* view movement (recoil minus your compensation), not individual bullet impacts.
- Crosshair is assumed at screen centre.
- Enemy health is always shown as **Unknown** — it cannot be read reliably from footage.
- NNAPI is deprecated on Android 15; on some models it may fail and the app falls back to CPU.
- Frame extraction uses `MediaMetadataRetriever` (simple, reliable, not the fastest possible decoder).
- The bundled starter model comes from Ultralytics (AGPL-3.0).

## Build

Pushing to this branch runs `.github/workflows/build.yml`: exports the starter model, builds a
release APK, publishes a GitHub release and commits `apk/MatchCoach.apk`. Optional secrets
`MC_KEYSTORE_B64` / `MC_KEY_PASS` give a permanent signing key so updates install over old builds.
