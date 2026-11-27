# Unbubble

> **0.1 preview.** The evidence-sufficiency assessment already performs well; the consequence assessment and the final reminders still have room to improve. See the numbers below.

**An Android app that points out, while you scroll, which sentences claim more than they show.**
It runs entirely on your phone: no internet permission, no server, no account, nothing collected.

<!-- [30-second GIF: scrolling a feed → a reminder slides in → tap → "The post doesn't say where this comes from."] -->

## What it does

When a post states something as fact, the stakes are high (your health or safety, your money, your rights), and the post shows
no real evidence for it, Unbubble marks that one sentence and says in one plain line what the post is missing:

> **Relates to medication safety**
> The post doesn't say where this comes from.

That's all. It doesn't ask you questions or tell you what to do.

**What it does not do**

- It doesn't decide whether a sentence is true. Missing evidence doesn't mean wrong.
- It doesn't look anything up and never goes online.
- It never takes sides. It doesn't care which side you or the author are on, and it uses the same yardstick for everyone.
- It leaves opinions, jokes, satire, questions, fiction, personal stories and low-stakes chatter alone.

It also shows a separate "Possible scam warning" for clear scam tactics, and a "You could look this up" note when a post points to a
report or record you could check yourself.

**Video (experimental):** many short videos put their claims right on the picture. With "Read video text" on in Settings, Unbubble
screenshots the video area on the phone while a video plays, reads the subtitles and on-screen text, and judges them by the same rules.
On a test phone, a reminder came about 6–10 seconds after a risky subtitle appeared. It uses more battery, so it is off by default; on
Android 14 or newer the app asks once during setup whether to turn it on. Audio is not used.

## How it decides

1. A small model on the phone reads a few basic facts about each sentence: is it stated as fact, what is it about, how serious would it be
   if it were wrong, and what evidence does the post give?
2. A fixed, public rulebook (called the "law code" during development, hence the folder name `law/` and the term inside the rule text) works out the result from those facts. The same facts always give the same result.

The system judges two parts: **1. evidence sufficiency** (does the factual claim lack sufficient support?) and **2. verification
necessity** (if it were wrong, would the consequences be serious enough to warrant checking?). Both must hold. In detail, a reminder needs **all** of: stated as fact · stakes level 4 or 5 · no real evidence in the post · the text is complete.
The plain-language guide explains the levels and every line the app can show: [How Unbubble decides](law/HOW_IT_WORKS_en.md).
The full rulebook is in [`law/`](law/) (typical cases involving real living people or real-country conflicts rewritten as fictional examples; article texts unchanged). The rule program is in [`law-program/`](law-program/), and its deciding part is checked with machine-verified proofs in [`lean/`](lean/).

## How well does it work?

This is the **0.1 preview**. We tested the frozen model **once** on a sealed exam: 2,000 public
posts it had never seen (2,364 judged units). The gold answers are **not human labels**: two AI readers (Claude Sonnet, plus Gemini
3.8 Flash or Claude Opus) read each unit under the same rulebook, and Claude Opus settled disagreements by citing the rulebook.

The project splits "should this claim be flagged for checking?" into two parts, evaluated separately and then combined (sealed
exam, 2,364 judged units):

| Part | Question | Precision | Recall |
|---|---|---|---|
| **1. Evidence-sufficiency assessment** | Does a factual claim lack sufficient support, so that it needs checking? | **85%** [83–86] | **75%** [73–77] |
| **2. Verification-necessity assessment (consequences)** | If the claim were wrong, would the consequences be serious enough to warrant checking (level 4+)? | **63%** [58–67] | **51%** [47–55] |
| **Combined: reminders the app shows** | Both parts must be right | **49%** [40–57] | **41%** [34–49] |

Parts 1 and 2 are post-hoc analyses; the combined line is the pre-registered metric. The evidence-sufficiency assessment already
performs well; the verification-necessity (consequence) assessment is the main area to improve, especially in long English posts,
and the focus of the next version. The combined numbers are still short of our own goal for 1.0 (precision ≥ 80%, recall ≥ 50%,
level-5 recall ≥ 60% in each language).

Every result on every test set, all listed in full, with how each gold set was made and its caveats:
[`eval/ALL_RESULTS.md`](eval/ALL_RESULTS.md). Exam report: [`eval/SEALED_EXAM_REPORT.md`](eval/SEALED_EXAM_REPORT.md).

## Privacy

- Everything happens on the phone. The app has **no internet permission**; there is no server and no account, so we receive nothing.
- You choose which apps it reads. Banking, payment, crypto, password-manager and authenticator apps and system settings are never read.
  Messaging, SMS and email apps are read only if you confirm each one. It never reads what you type or password fields.
- For images or videos with little text it may screenshot that app's window; with "Read video text" on, it screenshots the video area while
  a video plays. Text is read on the phone and the image is discarded at once, never saved or uploaded; it stops when the video is
  paused, you leave the video, or the screen locks.
- Flagged sentences stay in an on-phone history (not uploaded, not backed up) that you can delete anytime.

### Why it needs the Accessibility permission

To see the text on your screen while you read, Unbubble uses Android's Accessibility service, limited to the apps you pick. It reads
on-screen text only, never input fields. Android shows a strong warning for this permission because it is powerful: please read the
source if you want to verify what it does. There is no network code path to send anything anywhere.

## Install

The preview is not on Google Play. Download the APK from [Releases](../../releases) and check its SHA-256 against the `SHA256SUMS`
file attached to the same release.

The APK is about 0.36 GB.

Android 10 or newer ("Read video text" needs Android 14 or newer). Installing from outside Google Play needs "Install unknown apps" for your browser or file manager; Android will
warn you.

## Build from source

See [`app/BUILDING.md`](app/BUILDING.md): JDK 17 and the Android SDK; the repository ships a placeholder model, and
`app/tools/dev/android/drop-in-model.sh --l1-only` puts the layer-1 model (the kit files in [`model/`](model/) and the `.onnx` file
from Releases) into the APK.

## Feedback

There is no in-app network, so feedback can't be sent from the app. Please open an issue here. The in-app "Not right" button only hides the reminder on your phone.

## License

- Code (`app/`, `law-program/`, `lean/`) and the model (`model/`): Apache-2.0.
- Rulebook, the plain-language guide (`law/`) and the evaluation report (`eval/`): CC BY 4.0.
- Details and third-party notices: [`LICENSES.md`](LICENSES.md), [`NOTICE`](NOTICE).
- The gold sets, exam sets, collected posts and training data are not published.
- "Unbubble" and "戳泡泡" and the app icon are the names and mark of this project and are not licensed for other products.

Built by **Yifan Wang**.
Built with help from Claude.
