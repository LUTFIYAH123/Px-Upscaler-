# Upscaler (Android native)

Upscale gambar (AI Real-ESRGAN, offline) dan video (GPU: skala + penajaman).
Kotlin + Jetpack Compose, minSdk 29 (Android 10).

Build: push ke branch `main`, GitHub Actions membuat APK dan mengunggahnya ke Releases.

Model: realesr-general-x4v3 dari https://github.com/xinntao/Real-ESRGAN (lisensi BSD-3-Clause,
Copyright (c) 2021, Xintao Wang), dikonversi ke ONNX.
