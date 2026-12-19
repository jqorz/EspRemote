package com.esp32remote.app.provisioning

import java.io.ByteArrayOutputStream

/**
 * Minimal encoder for the protobuf wire format.
 * It covers what the RainMaker provisioning messages need: varints, bytes, strings and
 * nested messages.
 */
internal class PbWriter {
    private val out = ByteArrayOutputStream()

    fun varint(fieldNumber: Int, value: Long): PbWriter = apply {
        writeVarint(((fieldNumber shl 3) or WIRE_VARINT).toLong())
        writeVarint(value)
    }

    fun bytes(fieldNumber: Int, value: ByteArray): PbWriter = apply {
        writeVarint(((fieldNumber shl 3) or WIRE_BYTES).toLong())
        writeVarint(value.size.toLong())
        out.write(value)
    }

    fun string(fieldNumber: Int, value: String): PbWriter = bytes(fieldNumber, value.toByteArray(Charsets.UTF_8))

    fun message(fieldNumber: Int, block: PbWriter.() -> Unit): PbWriter =
        bytes(fieldNumber, PbWriter().apply(block).toByteArray())

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun writeVarint(value: Long) {
        var rest = value
        while (true) {
            if (rest and 0x7FL.inv() == 0L) {
                out.write(rest.toInt())
                return
            }
            out.write(((rest and 0x7F) or 0x80L).toInt())
            rest = rest ushr 7
        }
    }

    private companion object {
        const val WIRE_VARINT = 0
        const val WIRE_BYTES = 2
    }
}

/**
 * Minimal decoder for the protobuf wire format. Iterate with [next] and read each field
 * according to its type; fields that are not of interest are skipped with [skip].
 */
internal class PbReader(private val data: ByteArray, private val start: Int = 0, private val end: Int = data.size) {
    private var pos = start

    /** Field number of the current field; only valid after [next] returned true. */
    var field: Int = 0
        private set

    /** Wire type of the current field: 0 = varint, 2 = length delimited. */
    var wireType: Int = 0
        private set

    /** Advances to the next field. False when the message is at its end. */
    fun next(): Boolean {
        if (pos >= end) return false
        val tag = readVarint()
        field = (tag ushr 3).toInt()
        wireType = (tag and 7).toInt()
        return true
    }

    fun varint(): Long = readVarint()

    fun bytes(): ByteArray {
        val length = readVarint().toInt()
        val value = data.copyOfRange(pos, pos + length)
        pos += length
        return value
    }

    fun string(): String = String(bytes(), Charsets.UTF_8)

    /** Reads a nested message and runs [block] for each of its fields. */
    fun nested(block: (PbReader) -> Unit) {
        val reader = PbReader(bytes())
        while (reader.next()) block(reader)
    }

    /** Skips the value of the current field. */
    fun skip() {
        when (wireType) {
            0 -> varint()
            1 -> pos += 8
            2 -> bytes()
            5 -> pos += 4
            else -> throw IllegalArgumentException("Unsupported protobuf wire type $wireType")
        }
    }

    private fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val byte = data[pos++].toInt()
            result = result or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }
}
