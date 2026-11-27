package com.cognitivefirewall.android.freetier.law

import kotlinx.serialization.json.JsonObject

/**
 * What the on-device pipeline needs from a law program (free tier): the verdict of one item's facts and the
 * G2.13 追加款第三项 verdict when the student marks judgments unsure. Two generations implement it:
 *   [LawProgram]    law-program-1.6, modes v3.21 (law v1, the shipped STUDENT-02's law) and v3.22 (law v1.1, prepared only);
 *   [LawProgram118] law-program-1.18, mode v3.33 = the launch law (the on-device program follows v3.33).
 * [load] picks the generation from the law pack's mode. Which pack the app loads is the student manifest's `law_pack`: a model
 * pairs only with the law pack of the guide it was trained on (StudentManifest.requirePairsWith). Pure Kotlin.
 */
interface LawEngine {
    val pack: LawPack
    /** The law mode (stamped as law and law_base on every decision). */
    val mode: String
    /** The reference program version this generation reproduces (law-program-1.6 | law-program-1.18). */
    val program: String

    /** decide() on one item's flat facts (throws IllegalArgumentException / RuntimeException on facts the program refuses). */
    fun judge(facts: Facts): Judgment
    /** decideUnsure() on one item's flat facts with the judgments the answerer marks unsure. */
    fun judgeUnsure(facts: Facts, unsure: List<String>): Judgment

    /** A verdict with its record (the reference's JSON). */
    interface Judgment {
        val verdict: String
        /** The reason text of a decide() record; null for a decideUnsure() record (its decision carries the reason). */
        val reasonZh: String?
        fun toJson(): JsonObject
    }

    companion object {
        /** The launch law (frozen): the law the on-device program follows by default. */
        const val LAUNCH_LAW: String = "v3.33"
        /** Its law pack (assets/freetier). */
        const val LAUNCH_LAW_PACK: String = "law-pack-v3.33.json"

        /** The program generation for a pack: law-program-1.18 for the modes it implements, else law-program-1.6. */
        fun load(pack: LawPack): LawEngine = if (pack.mode in LawProgram118.MODES) LawProgram118(pack) else LawProgram(pack)
    }
}
