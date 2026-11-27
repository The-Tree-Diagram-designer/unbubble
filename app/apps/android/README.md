# Unbubble Android app (`apps/android`)

Kotlin + Jetpack Compose. The app reads on-screen text of apps the user picks (Android Accessibility service, plus
on-device OCR of window screenshots for text-poor images and videos), runs the on-device model and the law program, and
shows reminders. It has no internet permission.

Build, test and model drop-in: see [`../../BUILDING.md`](../../BUILDING.md).

Main entry points: `app/src/main/java/com/cognitivefirewall/android/` →
`platform/accessibility/CfAccessibilityService.kt`, `core/pipeline/ScanCoordinator.kt`,
`freetier/law/LawProgram118.kt` (Kotlin port of `../../../law-program/law-program.mjs`, mode v3.33).
