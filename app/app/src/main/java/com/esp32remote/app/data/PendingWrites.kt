package com.esp32remote.app.data

import android.util.Log

/**
 * Parameter values written to the cloud that the cloud has not reported back yet.
 *
 * The cloud accepts a write at once, but its node list keeps the old value until the node
 * has confirmed the new one. A poll that arrives in between would undo the change on the
 * screen. A pending value therefore covers the polled one until a poll brings the same value
 * (the node confirmed) or [TIMEOUT_MS] has passed without it (the node did not follow, so
 * what the cloud reports is the truth again).
 *
 * Main thread only.
 */
class PendingWrites {

    private class Pending(val value: Any?, val writtenAt: Long)

    private val pending = mutableMapOf<Triple<String, String, String>, Pending>()

    /** Records a value that is being written to [nodeId] at [now]; call it before sending it. */
    fun put(nodeId: String, device: String, param: String, value: Any?, now: Long = System.currentTimeMillis()) {
        pending[Triple(nodeId, device, param)] = Pending(value, now)
    }

    /** Forgets a write that the cloud did not accept. */
    fun remove(nodeId: String, device: String, param: String) {
        pending.remove(Triple(nodeId, device, param))
    }

    /** Whether a written value of any node is still waiting for its confirmation. */
    val isAwaiting: Boolean get() = pending.isNotEmpty()

    /** [values] of [nodeId] with every value that is still awaited put over the reported ones. */
    fun apply(nodeId: String, values: Map<String, Map<String, Any?>>, now: Long = System.currentTimeMillis()): Map<String, Map<String, Any?>> {
        var result = values
        for (key in pending.keys.toList()) {
            val (id, device, param) = key
            if (id != nodeId) continue
            val awaited = pending.getValue(key)
            val reported = values[device]?.get(param)
            val waiting = now - awaited.writtenAt
            when {
                same(reported, awaited.value) -> {
                    Log.d(TAG, "$device.$param confirmed by the node after ${waiting / 100.0} s")
                    pending.remove(key)
                }
                waiting >= TIMEOUT_MS -> {
                    Log.d(TAG, "$device.$param was not confirmed within $TIMEOUT_MS ms; showing what the cloud reports")
                    pending.remove(key)
                }
                else -> result = result + (device to (result[device].orEmpty() + (param to awaited.value)))
            }
        }
        return result
    }

    fun apply(node: RmNode, now: Long = System.currentTimeMillis()): RmNode =
        node.withValues(apply(node.id, node.values, now))

    fun apply(nodes: List<RmNode>, now: Long = System.currentTimeMillis()): List<RmNode> = nodes.map { apply(it, now) }

    /** Equality of two parameter values; the cloud may report 1.0 for 1. */
    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        else -> a == b
    }

    private companion object {
        const val TAG = "PendingWrites"

        /** How long a written value is kept on the screen without the node confirming it. */
        const val TIMEOUT_MS = 30_000L
    }
}
