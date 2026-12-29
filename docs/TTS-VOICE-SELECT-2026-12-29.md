# TTS 音色选择（单④ · 台账 reczz28r0sr4Aus0）

> 分支 scratch/ydywb-orders-1229，接在单③ Edge 加固之上（同人同基线）。
> 12-29 开工首版：数据结构、目录、持久化、缓存键隔离、UI 入口、试听复用已落；真机听感待 owner 复验。

## 交付对照台账五条

1. **设置页中文音色列表 ≥6 档 + 试听**
   - `VoiceCatalog.edgeVoices` 7 档：晓伊（默认）/ 云希 / 云扬 / 云健 / 晓涵 / 晓萌 / 云夏。
   - 入口在「它」卡齿轮 → 语音设置块：新增「音色（网络播报用）」chip 组，选中即生效；
     「试听一句」沿用既有 `previewVoice()`，试听读的就是当前所选音色。
2. **选择持久化（prefs）**
   - `AppRuntime.voiceId` StateFlow + `setVoiceId()`；写入 `demo` prefs 的 `voice_id`，
     `ScreenVoice(initialVoiceId=...)` 冷启回灌；旧偏好/未知 id 由 `VoiceCatalog.normalizeId`
     兜底回默认晓伊。
3. **播报与缓存键带所选音色**
   - `NetVoice.fetch(text, tone, voiceId)`：缓存键 `text|tone.rate|tone.pitch|voiceId`，
     **换音色不串缓存**；`EdgeSpeech.synthesize(voice=voiceId)` 原样透传 SSML voice name。
   - `ScreenVoice` 的两处合成（推屏 `synthesizeOne` / 本机试听 `playNet`）都带 `_voiceId`。
4. **回落链保留**
   - Azure 固定只有晓伊：仅当所选音色=晓伊 且 `AzureSpeech.configured` 时参与；
   - Edge 用同一所选音色名对应（含单③节流+指数退避）；
   - 百度无音色参数保持末位，来源格如实写 `baidu`；全不通再退本机引擎（`system`）。
5. **CosyVoice 第二 provider 预留**
   - `ProviderVoice(provider, voiceId, display)` 通用结构（core/ai/VoiceCatalog.kt），
     Edge 档位已装入；以后百炼模型开通后 CosyVoice 条目直接进同一目录，调用方不用改。

## 验收判据对照与真机自验

- 切换音色后播报声音真变：真机在语音设置里切「云希」→ 点「试听一句」应听到男声；
  再切「晓萌」→ 试听应换女声。
- 缓存键隔离：`VoiceCatalogTest` + 代码级键含 voiceId；真机切换音色后同一句话应重新合成
  （来源格不带「·缓存」的旧音色条目）。
- 试听可用：沿用既有试听按钮。
- 闸门：core/app 全量用例无回归（新增 `VoiceCatalogTest` 3 例 + `VoiceIdPersistTest` 2 例）。

## 口径备注

- Edge 各音色可用性以实测为准；若真机发现某档 Edge 返回空音频，`EdgeSpeechPolicy`
  会退避重试后落百度/本机，届时把该档从 `VoiceCatalog.edgeVoices` 摘掉即可。
- 本单未做「App 侧音色与屏侧音色分工」以外的固件改动。
