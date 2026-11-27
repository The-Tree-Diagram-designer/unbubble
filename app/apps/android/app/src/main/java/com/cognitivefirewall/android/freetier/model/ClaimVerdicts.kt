package com.cognitivefirewall.android.freetier.model

import com.cognitivefirewall.android.core.contracts.ClaimScope
import com.cognitivefirewall.android.core.contracts.ClaimVerdict
import com.cognitivefirewall.android.core.contracts.ClaimVerdictKind
import com.cognitivefirewall.android.core.contracts.IncidentalSentence
import com.cognitivefirewall.android.core.contracts.SearchLead
import com.cognitivefirewall.android.core.contracts.SentencePosition
import com.cognitivefirewall.android.freetier.law.Facts
import com.cognitivefirewall.android.freetier.law.LawProgram118
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The law program's claims-form answer ([MultiClaimDecoder.Judged]) -> the UI's [ClaimVerdict] list. One entry per claim whose
 * fact verdict (after the doubt rule, decideUnsure) is `nudge` or `needs_trace`, plus at most one POST entry for the scam channel
 * (scam_alert -> SCAM_WARNING, scam_verify_prompt -> SCAM_VERIFY). no_nudge / not_judged present nothing. The scam entry comes
 * first, then the claims in reading order. Incidental level-5 sentences (F10): an INCIDENTAL_SENTENCE verdict carries the
 * sentence the F10 pointer LOCATED (MultiClaimDecoder.IncidentalPointer; none = unlocated, as before), and a main-claim nudge
 * whose incidental sentence the law reminds together with it ("一并提示") is followed by its own INCIDENTAL_SENTENCE nudge when
 * that sentence was LOCATED (nothing extra otherwise, as before). [ClaimVerdict.incidentalSentence] exposes the state. Pure Kotlin.
 */
object ClaimVerdicts {
    /** A located sentence: its position in the analysed unit and (for the reminder history only) its text. */
    class Located(val position: SentencePosition, val text: String?) {
        override fun toString(): String = "Located(${position.index}, located=${position.located})"
    }

    /** [locate]: sentence index (0 = headline slot) -> where it is in the analysed unit; null when it cannot be placed. */
    fun of(judged: MultiClaimDecoder.Judged, locate: (Int) -> Located?): List<ClaimVerdict> {
        val u = judged.unsure ?: return emptyList()
        val d = judged.decoded
        val outs = u.claimOutputs ?: return emptyList()
        val n = d.claims.size
        val deciding = (u.multi?.get("deciding_claim") as? JsonPrimitive)?.intOrNull
        val list = ArrayList<ClaimVerdict>()
        fun postLevel(kind: ClaimVerdictKind, reason: String, lead: SearchLead?) =
            ClaimVerdict(kind, null, n, ClaimScope.POST, null, null, null, reason, lead, null, deciding = false)
        when (u.scamVerdict) {
            "scam_alert" -> list.add(postLevel(ClaimVerdictKind.SCAM_WARNING, "scam.warning", null))
            "scam_verify_prompt" -> list.add(postLevel(ClaimVerdictKind.SCAM_VERIFY, "scam.verify", SearchLead.PUBLIC_CHANNEL))
        }
        outs.forEachIndexed { i, o ->
            val c = d.claims.getOrNull(i) ?: return@forEachIndexed
            val facts = c.facts
            val unsure = o.unsure.isNotEmpty()
            val main = { c.sentence?.takeIf { it >= 0 }?.let(locate) }
            val inc = c.incidental
            val incLoc = { inc.located?.let(locate) }
            when (o.factVerdict) {
                "nudge" -> {
                    val incidental = o.nudgeScope == "incidental_sentence"
                    val loc = if (incidental) incLoc() else main()
                    val also = !incidental && o.decision.incidental.status == "satisfied" && !o.incidentalWithdrawn
                    list.add(ClaimVerdict(
                        kind = ClaimVerdictKind.NUDGE, claimIndex = i, claimCount = n,
                        scope = if (incidental) ClaimScope.INCIDENTAL_SENTENCE else ClaimScope.MAIN_CLAIM,
                        sentence = loc?.position, sentenceText = loc?.text?.takeIf { loc.position.located },
                        level = if (incidental) 5 else o.decision.level,
                        reasonKey = if (incidental) "nudge.incidental_level5" else nudgeReason(facts), searchLead = null,
                        authorOwnSide = ownSide(facts), deciding = deciding == i,
                        alsoIncidentalLevel5 = also,
                        unsure = unsure,
                        impact = facts["F6a"], f2 = facts["F2"], f7 = facts["F7"], f8 = facts["F8"], f9 = facts["F9"],
                        incidentalSentence = if (incidental || also) inc.state else null,
                    ))
                    if (also && inc.state == IncidentalSentence.LOCATED) {
                        val l = incLoc()
                        list.add(ClaimVerdict(
                            kind = ClaimVerdictKind.NUDGE, claimIndex = i, claimCount = n, scope = ClaimScope.INCIDENTAL_SENTENCE,
                            sentence = l?.position, sentenceText = l?.text?.takeIf { l.position.located },
                            level = 5, reasonKey = "nudge.incidental_level5", searchLead = null,
                            authorOwnSide = ownSide(facts), deciding = false, unsure = unsure,
                            impact = facts["F6a"], f2 = facts["F2"], f7 = facts["F7"], f8 = facts["F8"], f9 = facts["F9"],
                            incidentalSentence = inc.state,
                        ))
                    }
                }
                "needs_trace" -> {
                    val mainScope = o.mainFactVerdict == "needs_trace"
                    val lead = if (mainScope) traceLead(o.decision, facts) else SearchLead.RELAYED_NAMED_SOURCE
                    val loc = if (mainScope) main() else incLoc()
                    list.add(ClaimVerdict(
                        kind = ClaimVerdictKind.NEEDS_TRACE, claimIndex = i, claimCount = n,
                        scope = if (mainScope) ClaimScope.MAIN_CLAIM else ClaimScope.INCIDENTAL_SENTENCE,
                        sentence = loc?.position, sentenceText = loc?.text?.takeIf { loc.position.located },
                        level = if (mainScope) o.decision.level else 5,
                        reasonKey = lead?.let { "trace." + it.name.lowercase() } ?: "trace.unsure", searchLead = lead,
                        authorOwnSide = ownSide(facts), deciding = deciding == i, unsure = unsure,
                        impact = facts["F6a"], f2 = facts["F2"], f7 = facts["F7"], f8 = facts["F8"], f9 = facts["F9"],
                        incidentalSentence = if (mainScope) null else inc.state,
                    ))
                }
            }
        }
        return list
    }

    /** The self-question family of a nudge, from what the evidence facts say is missing (as OnDeviceRisk.signalOf). */
    fun nudgeReason(f: Facts): String = when {
        f["F9"] == "generalised" || f["F7"] == "L_scope_exceeded" -> "nudge.overgeneralization"
        f["F7"] == "L_hearsay" || f["F2"] == "unsourced_news" || f["F2"] == "doubting_forward" -> "nudge.rumor_or_hearsay"
        f["F7"] in listOf("L_speaker_only", "L_media_relay", "L_vague_study", "L_self_serving", "L_self_citation", "L_unseen_media") -> "nudge.unverifiable_source"
        else -> "nudge.unsourced_claim"
    }

    /** Where a main-claim trace would look (the law's trace record first, then the source fact). */
    fun traceLead(d: LawProgram118.Decision, f: Facts): SearchLead? = when {
        d.trace.repsrc || f["F2"] == "reports_named_report" -> SearchLead.NAMED_REPORT
        d.trace.shownOriginal -> SearchLead.SHOWN_ORIGINAL
        f["F8"] == "named_primary_source" || f["F8"] == "named_weak_source" -> SearchLead.NAMED_SOURCE
        f["F8"] == "public_record_expected" -> SearchLead.PUBLIC_RECORD
        f["F8"] == "attribution_doubt" -> SearchLead.ATTRIBUTION
        else -> null
    }

    /** See [ClaimVerdict.authorOwnSide]: the law's position class of the claim's F2. */
    fun ownSide(f: Facts): Boolean? = when (f["F2"]) {
        "asserts_own", "stance_by_selection" -> true
        "reports_no_stance", "both_sides", "reports_named_report", "doubting_forward" -> false
        else -> null
    }
}
