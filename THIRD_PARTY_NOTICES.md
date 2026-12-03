# Third-Party Open-Source Notices

This project incorporates and depends on the following open-source software and models (downloaded automatically at build time and excluded from source control):

---

## 1. sherpa-onnx (v2.0.3)

- **Project**: Next-gen Kaldi (`k2-fsa/sherpa-onnx`)
- **Repository**: https://github.com/k2-fsa/sherpa-onnx
- **Artifact**: `sherpa-onnx-2.0.3.aar` (Apache License 2.0)
- **License**: Apache License, Version 2.0

```text
Copyright 2022-2025 Xiaomi Corporation (author: Fangjun Kuang) and Next-gen Kaldi contributors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0
```

---

## 2. sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01-mobile

- **Source**: https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models
- **ModelScope**: https://www.modelscope.cn/pkufool/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01
- **Training Toolkit / Dataset**: Next-gen Kaldi (`icefall`) trained on WenetSpeech L (10,000h)
- **License**: Apache License, Version 2.0

---

## 3. Kotlin Standard Library (`kotlin-stdlib` 2.0.21)

- **Project**: Kotlin (`JetBrains/kotlin`)
- **Repository**: https://github.com/JetBrains/kotlin
- **License**: Apache License, Version 2.0 (runtime transitive dependency required by `sherpa-onnx` Android AAR Kotlin API wrapper)

---

## Non-Affiliation Notice

"小爱同学" and "小米 / HyperOS / 澎湃 OS" are trademarks of Xiaomi Inc. This project is an independent open-source utility and is not affiliated with, endorsed by, or bundled with any Xiaomi proprietary binaries, audio assets, or voiceprint modules. All system tones played by this app are read locally from the user's device, and assistant invocation uses the standard Android `android.intent.action.ASSIST` intent.
