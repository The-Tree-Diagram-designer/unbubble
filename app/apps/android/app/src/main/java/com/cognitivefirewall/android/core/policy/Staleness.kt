package com.cognitivefirewall.android.core.policy

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Port of the TypeScript reference staleness rules: in-flight quick-scan bookkeeping.
 * A result is usable only if its request is still the live one for its view, was sent in the current epoch and
 * its content is still on screen; everything else is dropped, never queued. Holds opaque ids only.
 * Not thread-safe: confine to one thread.
 */

const val DEFAULT_VIEW_ID: String = "active"

/** Remembered outcomes, so late or duplicate deliveries are rejected with a reason. */
const val MAX_SETTLED_REQUESTS: Int = 256

/** PENDING_SETTLE_REASONS (PENDING_ABORT_REASONS are the five from SUPERSEDED to ABORTED). */
@Serializable
enum class PendingSettleReason {
    @SerialName("accepted") ACCEPTED,
    @SerialName("unknown_request") UNKNOWN_REQUEST,
    @SerialName("already_settled") ALREADY_SETTLED,
    @SerialName("superseded") SUPERSEDED,
    @SerialName("epoch_invalidated") EPOCH_INVALIDATED,
    @SerialName("content_changed") CONTENT_CHANGED,
    @SerialName("app_changed") APP_CHANGED,
    @SerialName("aborted") ABORTED,
    @SerialName("stale_epoch") STALE_EPOCH,
    @SerialName("content_not_visible") CONTENT_NOT_VISIBLE,
}

data class PendingSettleResult(val accepted: Boolean, val reason: PendingSettleReason)

/** `currentAppId` argument of [PendingRequestTracker.settle]: not passed, or passed (null = unknown, fails closed). */
sealed interface CurrentApp {
    data object NotChecked : CurrentApp

    data class Is(val appId: String?) : CurrentApp
}

class PendingRequestTracker {
    private class Pending(val contentId: String, val epoch: Long, val appId: String?, val viewId: String)

    private val pending = LinkedHashMap<String, Pending>()
    private val byView = HashMap<String, String>()
    private val settled = LinkedHashMap<String, PendingSettleReason>()
    private var floorEpoch = 0L

    /**
     * Registers a request about to be sent; returns the ids to abort: the previous request of the same view
     * (superseded), or this one if its epoch is already invalidated (then it must not be sent). Ids must be unique.
     */
    fun register(requestId: String, contentId: String, epoch: Long, appId: String? = null, viewId: String = DEFAULT_VIEW_ID): List<String> {
        require(requestId !in pending && requestId !in settled) { "requestId must be unique" }
        require(epoch >= 0) { "epoch must be a non-negative integer" }
        if (epoch < floorEpoch) {
            remember(requestId, PendingSettleReason.EPOCH_INVALIDATED)
            return listOf(requestId)
        }
        val aborted = ArrayList<String>()
        byView[viewId]?.let {
            drop(it, PendingSettleReason.SUPERSEDED)
            aborted += it
        }
        pending[requestId] = Pending(contentId, epoch, appId, viewId)
        byView[viewId] = requestId
        return aborted
    }

    /** INVALIDATE_PENDING(epoch). */
    fun invalidateBelow(epoch: Long): List<String> {
        floorEpoch = maxOf(floorEpoch, epoch)
        return dropWhere(PendingSettleReason.EPOCH_INVALIDATED) { it.epoch < floorEpoch }
    }

    fun onContentChanged(contentId: String): List<String> = dropWhere(PendingSettleReason.CONTENT_CHANGED) { it.contentId == contentId }

    /** Any foreground app change drops everything. */
    fun onAppChanged(): List<String> = dropWhere(PendingSettleReason.APP_CHANGED) { true }

    /** Caller-side cancellation (timeout, network error). Frees the view slot. */
    fun abort(requestId: String): Boolean {
        if (requestId !in pending) return false
        drop(requestId, PendingSettleReason.ABORTED)
        return true
    }

    /** Settles a delivered result exactly once. */
    fun settle(requestId: String, currentEpoch: Long, visibleContentIds: Set<String>, currentApp: CurrentApp = CurrentApp.NotChecked): PendingSettleResult {
        val request = pending[requestId] ?: return PendingSettleResult(false, settled[requestId] ?: PendingSettleReason.UNKNOWN_REQUEST)
        val reason = verdict(request, currentEpoch, visibleContentIds, currentApp)
        drop(requestId, if (reason == PendingSettleReason.ACCEPTED) PendingSettleReason.ALREADY_SETTLED else reason)
        return PendingSettleResult(reason == PendingSettleReason.ACCEPTED, reason)
    }

    fun accept(requestId: String, currentEpoch: Long, visibleContentIds: Set<String>, currentApp: CurrentApp = CurrentApp.NotChecked): Boolean =
        settle(requestId, currentEpoch, visibleContentIds, currentApp).accepted

    fun isPending(requestId: String): Boolean = requestId in pending

    fun hasPendingContent(contentId: String): Boolean = pending.values.any { it.contentId == contentId }

    val pendingCount: Int get() = pending.size

    private fun verdict(r: Pending, currentEpoch: Long, visible: Set<String>, currentApp: CurrentApp): PendingSettleReason {
        if (r.epoch < floorEpoch) return PendingSettleReason.EPOCH_INVALIDATED
        if (r.epoch != currentEpoch) return PendingSettleReason.STALE_EPOCH
        // Fail closed: once a current app is passed, null (unknown now) or another package never matches.
        if (currentApp is CurrentApp.Is && (currentApp.appId == null || currentApp.appId != r.appId)) return PendingSettleReason.APP_CHANGED
        return if (r.contentId in visible) PendingSettleReason.ACCEPTED else PendingSettleReason.CONTENT_NOT_VISIBLE
    }

    private fun dropWhere(reason: PendingSettleReason, predicate: (Pending) -> Boolean): List<String> {
        val ids = pending.filterValues(predicate).keys.toList()
        ids.forEach { drop(it, reason) }
        return ids
    }

    private fun drop(requestId: String, reason: PendingSettleReason) {
        val r = pending[requestId]
        if (r != null && byView[r.viewId] == requestId) byView.remove(r.viewId)
        pending.remove(requestId)
        remember(requestId, reason)
    }

    private fun remember(requestId: String, reason: PendingSettleReason) {
        settled.remove(requestId)
        settled[requestId] = reason
        while (settled.size > MAX_SETTLED_REQUESTS) settled.remove(settled.keys.first())
    }
}
