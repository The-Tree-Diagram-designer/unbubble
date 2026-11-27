package com.cognitivefirewall.android.debug.reminder

import com.cognitivefirewall.android.core.reading.ReadingPipeline
import com.cognitivefirewall.android.core.reading.ReadingPorts
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.UnitAnalyzer
import com.cognitivefirewall.android.freetier.OnDeviceUnitAnalyzer
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.MultiClaimSpec
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.text.Sentences
import com.cognitivefirewall.android.ui.reminder.ReadingPost
import com.cognitivefirewall.android.ui.reminder.ReadingReminderCollector

/*
 * FAKE DATA, DEBUG BUILDS ONLY (src/debug: never in a release build). Runs the REAL reading flow end to end on an INVENTED post:
 * dwell gate -> session -> OnDeviceUnitAnalyzer (FAKE student: it does not read the text, it replays a fixed sample) ->
 * MultiClaimDecoder -> law program -> ClaimVerdict -> ReadingReminderCollector -> ReminderPostUi. Nothing is read from the screen;
 * the post is invented and every sentence says "示例 / Sample". The results are sample = true posts (labelled on every screen).
 * With [run]'s realAnalyzer (debug `model_read`) the same invented post goes through the BUNDLED model's real chain instead.
 */
object FakeReading {
    const val DEFAULT_SAMPLE: String = "three_claims_mixed"

    /** The invented post (no title: a feed item, judged and shown on one screen). */
    fun body(lang: String): String = if (lang == "zh") {
        "（示例）吃降压药的人全都可以在血压正常后自己停药。\n（示例）一个虚构的医学会发布的指南里也是这么写的。\n（示例）附上一张药盒的照片。"
    } else {
        "(Sample) Everyone on blood pressure pills can stop them on their own once the readings are normal.\n" +
            "(Sample) A made-up medical society's guideline says the same.\n(Sample) A photo of the pill box is attached."
    }

    /** The posts the flow would hand to the screens for [sample] (a FakeStudentModel sample name). */
    fun run(
        lawPackJson: String,
        lang: String,
        appId: String,
        appLabel: String?,
        sessionPrefix: String,
        wallNowMs: Long,
        sample: String = DEFAULT_SAMPLE,
        /** The analyzer to run instead of the FAKE student (debug `model_read`: the bundled model's real chain on this invented post). */
        realAnalyzer: UnitAnalyzer? = null,
    ): List<ReadingPost> {
        val analyzer = realAnalyzer ?: run {
            val law = LawProgram118(LawPack.parse(lawPackJson))
            val spec = MultiClaimSpec.fromLawPack(law.pack)
            OnDeviceUnitAnalyzer(MultiClaimDecoder(spec, law), SentenceEncoder { FakeStudentModel.encode(it) }, FakeStudentModel(spec).with(sample))
        }
        val collector = ReadingReminderCollector(appLabel = { appLabel }, sessionPrefix = sessionPrefix, wallClock = { wallNowMs })
        val pipeline = ReadingPipeline(
            ports = object : ReadingPorts {
                // Invented text handed in here, not a read of any app: there is no session to check.
                override fun authorized(appId: String): Boolean = true
            },
            analyzer = analyzer,
            sink = collector,
            salt = "debug-fake-reading-not-an-install-salt",
            wallClock = { wallNowMs },
            splitter = Sentences::splitSentences,
        )
        val text = body(lang)
        pipeline.onRead(ScreenRead(appId, null, text, at = 0))
        pipeline.onRead(ScreenRead(appId, null, text, at = 1_500)) // 1.5 s on the same screen: the dwell is met
        return collector.drain()
    }
}
