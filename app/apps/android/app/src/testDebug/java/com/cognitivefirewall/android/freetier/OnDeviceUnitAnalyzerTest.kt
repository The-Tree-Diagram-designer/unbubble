package com.cognitivefirewall.android.freetier

import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.reading.ReadingSessionTracker
import com.cognitivefirewall.android.core.reading.ScreenRead
import com.cognitivefirewall.android.core.reading.StitchConfig
import com.cognitivefirewall.android.freetier.law.LawPack
import com.cognitivefirewall.android.freetier.law.LawProgram118
import com.cognitivefirewall.android.freetier.model.FakeStudentModel
import com.cognitivefirewall.android.freetier.model.MultiClaimDecoder
import com.cognitivefirewall.android.freetier.model.MultiClaimSpec
import com.cognitivefirewall.android.freetier.model.SentenceEncoder
import com.cognitivefirewall.android.freetier.model.StudentModel
import com.cognitivefirewall.android.freetier.model.StudentModelOutput
import com.cognitivefirewall.android.freetier.text.EncodedPost
import com.cognitivefirewall.android.freetier.text.Sentences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A stitched unit -> FAKE student -> decoder -> law v3.33 -> ClaimVerdicts placed back in the unit text. Fictional texts. */
class OnDeviceUnitAnalyzerTest {
    private val law = LawProgram118(LawPack.parse(File("src/main/assets/freetier/law-pack-v3.33.json").readText()))
    private val spec = MultiClaimSpec.fromLawPack(law.pack)
    private val decoder = MultiClaimDecoder(spec, law)
    private val salt = "test-salt-0123456789abcdef"
    private var now = 0L

    private fun analyzer(sample: String) = OnDeviceUnitAnalyzer(decoder, SentenceEncoder { FakeStudentModel.encode(it) }, FakeStudentModel(spec).with(sample), { now += 1_000_000; now })

    private fun unit(title: String?, body: String) = ReadingSessionTracker(StitchConfig(), salt, Sentences::splitSentences)
        .onRead(ScreenRead("org.example.news", title, body, at = 1_500), dwellQualified = true, settled = true).unit!!

    private val s1 = "虚构的青石镇公告说，镇上的水车从下个月起每天只转六个小时。"
    private val s2 = "公告还称，停转是因为河道里的淤泥让水位下降了百分之四十。"

    @Test fun theNudgedSentenceIsPlacedInTheUnitText() {
        val u = unit("虚构青石镇水车停转的说明", "$s1\n$s2")
        val j = analyzer("one_nudge_l5").analyze(u)
        assertFalse(j.failed); assertTrue(j.fake); assertEquals("nudge", j.postVerdict); assertEquals(1, j.modelCalls); assertTrue(j.modelNanos > 0)
        val v = j.verdicts.single()
        assertEquals(ClaimVerdictKind.NUDGE, v.kind)
        val p = v.sentence!!
        assertFalse(p.inHeadline); assertEquals(s1, u.text.substring(p.start, p.end)); assertEquals(s1, v.sentenceText)
        assertEquals("it maps back to the unit sentence", u.sentences[0].key, u.sentenceAt(p.start)!!.key)
    }

    @Test fun aSecondSentenceAndAnUntitledUnit() {
        val u = unit(null, "$s1\n$s2")
        val p = analyzer("two_claims_nudge_second").analyze(u).verdicts.single().sentence!!
        assertEquals(s2, u.text.substring(p.start, p.end))
    }

    @Test fun decoderAnomaliesAreCountedNotFatal() {
        val j = analyzer("pointer_out_of_range").analyze(unit("虚构标题", "$s1\n$s2"))
        assertEquals(1, j.flags["pointer_out_of_range"]); assertNull(j.verdicts.single().sentence)
        val z = analyzer("zero_slots").analyze(unit("虚构标题", "$s1\n$s2"))
        assertTrue(z.failed); assertTrue(z.verdicts.isEmpty())
    }

    @Test fun aModelThatThrowsIsAQuietFailure() {
        val broken = object : StudentModel {
            override val id = "broken"; override val fake = true
            override fun run(item: EncodedPost): StudentModelOutput = throw IllegalStateException("model gone")
        }
        val j = OnDeviceUnitAnalyzer(decoder, SentenceEncoder { FakeStudentModel.encode(it) }, broken).analyze(unit("虚构标题", s1))
        assertTrue(j.failed); assertEquals(1, j.modelCalls); assertTrue(j.verdicts.isEmpty())
    }
}
