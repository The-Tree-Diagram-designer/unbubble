# 更新记录 / Changelog

## 0.1.0 预览版 / preview（2026-11）

**中文**

第一个公开的预览版。安卓 App，全部在手机上运行，没有联网权限。

- 刷手机时，遇到“当事实说、后果严重（健康安全、钱、权利等）、却没给出真正依据”的句子，标出那一句，用一句话说明缺了什么。
- 明显的诈骗手法单独弹出“疑似诈骗提醒”；提到可以自己去查的报告或记录时，放进“待核对”。
- 视频画面上的字幕和文字（实验性，默认关闭；安卓 14 及以上的手机第一次打开 App 时会问）。
- 判断规则公开（`law/`），判定部分用 Lean 机器证明验证过（`lean/`）。
- 第一层手机模型（mmBERT 微调，int8，约 330 MB）。

已知问题：
- 提醒约一半还不够准，主要是对“说错了后果有多严重”的判断有待提升；依据充分性判断已较准确。数字见 `eval/`。
- 视频认字比较耗电（播放时约占一个 CPU 核），花体、繁体大字会认错一些字；不处理语音。
- 只在 Pixel 8a（安卓 17）上做过真机测试。

**English**

The first public preview. An Android app that runs entirely on the phone, with no internet permission.

- While you scroll, it marks sentences stated as fact, with high stakes (health and safety, money, rights …) and no real evidence,
  and says in one line what is missing.
- A separate "Possible scam warning" for clear scam tactics; a "You could look this up" note when a post points to a record you can check.
- Text burned into videos (experimental, off by default; on Android 14 or newer the app asks once during setup).
- The rulebook is public (`law/`); its deciding part is checked with machine-verified Lean proofs (`lean/`).
- Layer-1 phone model (fine-tuned mmBERT, int8, about 330 MB).

Known issues:
- About half of the reminders are not yet accurate enough, mainly in judging how serious it would be if a claim were wrong; the
  evidence-sufficiency assessment already performs well. Numbers in `eval/`.
- Reading video text uses a lot of battery (about one CPU core while a video plays) and misreads some stylised or traditional
  Chinese characters; audio is not used.
- Tested on a real phone only on a Pixel 8a (Android 17).
