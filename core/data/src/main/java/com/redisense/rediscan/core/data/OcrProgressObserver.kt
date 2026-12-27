package com.redisense.rediscan.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Posts/updates/cancels the OCR progress notification — reactive on Room, not tied to
 * [OcrBackfillWorker]'s own lifecycle (that worker just calls `enqueueOcrBackfill()` and returns
 * immediately; the actual recognition work happens afterward, asynchronously, in [PageOcrQueue]).
 * Covers backfill AND regular per-capture/import OCR — anything that leaves pages with a null
 * `ocrHash` shows up here, not just the backfill sweep. Application-scoped, same
 * construct-once-via-Hilt-field-injection pattern as [PageOcrQueue]/`PageProcessingQueue`.
 *
 * [observePagesMissingOcrCount]/[observeOcrEligiblePageCount] are library-wide counts, not scoped
 * to any one import — so [batchTotal] tracks "how much was pending when OCR most recently resumed
 * from fully-caught-up," the same "current batch" heuristic `PageProcessingQueue.totalInBatch`
 * already uses, so the notification reads as "N of M for what's running now" instead of an
 * ever-growing whole-library total that a user re-triggering the same import multiple times would
 * otherwise watch climb higher and higher without ever visibly restarting.
 */
@Singleton
class OcrProgressObserver @Inject constructor(
    pageDao: PageDao,
    @ApplicationContext context: Context,
) {
    init {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            var batchTotal = 0
            combine(pageDao.observePagesMissingOcrCount(), pageDao.observeOcrEligiblePageCount()) { missing, total -> missing to total }
                .collect { (missing, total) ->
                    if (missing <= 0) {
                        batchTotal = 0 // fully caught up — next burst of work starts a fresh baseline, not a continuation of this one
                        ProgressNotifications.cancel(context, ProgressNotifications.OCR_NOTIFICATION_ID)
                    } else {
                        // Resuming from idle (batchTotal == 0) or more work arriving mid-batch (missing grew
                        // past the current baseline, e.g. a second import started before the first finished
                        // OCR) both raise the baseline — never lower it, so progress never runs backward.
                        if (missing > batchTotal) batchTotal = missing
                        ProgressNotifications.notifyProgress(
                            context, ProgressNotifications.OCR_NOTIFICATION_ID, "Recognizing text",
                            current = (batchTotal - missing).coerceAtLeast(0), total = batchTotal,
                        )
                    }
                }
        }
    }
}
