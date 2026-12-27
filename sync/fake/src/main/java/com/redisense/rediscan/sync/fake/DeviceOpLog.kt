package com.redisense.rediscan.sync.fake

import com.redisense.rediscan.core.sync.Op
import com.redisense.rediscan.core.sync.encodeJsonl

/** One device's local pending-op buffer — what `MultiDeviceSyncTest` flushes as a segment into [FakeProvider]. */
class DeviceOpLog {
    private val pending = mutableListOf<Op>()

    fun append(op: Op) {
        pending += op
    }

    /** Segments are immutable (SPEC §8) — flushing clears the local buffer, the caller writes the returned text as a brand-new file. */
    fun flush(): String {
        val text = encodeJsonl(pending)
        pending.clear()
        return text
    }
}
