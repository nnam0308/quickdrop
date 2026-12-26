package com.quickdrop.protocol

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Minimal pure-Kotlin protobuf wire-format encoder/decoder (proto2/proto3 compatible).
 * Avoids any dependency on GMS or heavy reflection-based protobuf runtimes.
 */
object ProtobufWriter {
    fun write(block: Builder.() -> Unit): ByteArray = Builder().apply(block).toByteArray()

    class Builder {
        private val out = ByteArrayOutputStream()

        fun writeVarint(value: Long) {
            var v = value
            while (true) {
                if ((v and 0x7FL.inv()) == 0L) {
                    out.write(v.toInt())
                    return
                }
                out.write(((v.toInt() and 0x7F) or 0x80))
                v = v ushr 7
            }
        }

        fun writeTag(fieldNumber: Int, wireType: Int) {
            writeVarint(((fieldNumber shl 3) or wireType).toLong())
        }

        fun writeInt32(fieldNumber: Int, value: Int, writeDefault: Boolean = false) {
            if (!writeDefault && value == 0) return
            writeTag(fieldNumber, WIRE_VARINT)
            writeVarint(value.toLong())
        }

        fun writeUInt32(fieldNumber: Int, value: Int, writeDefault: Boolean = false) {
            if (!writeDefault && value == 0) return
            writeTag(fieldNumber, WIRE_VARINT)
            writeVarint(value.toLong() and 0xFFFFFFFFL)
        }

        fun writeInt64(fieldNumber: Int, value: Long, writeDefault: Boolean = false) {
            if (!writeDefault && value == 0L) return
            writeTag(fieldNumber, WIRE_VARINT)
            writeVarint(value)
        }

        fun writeBool(fieldNumber: Int, value: Boolean, writeDefault: Boolean = false) {
            if (!writeDefault && !value) return
            writeTag(fieldNumber, WIRE_VARINT)
            out.write(if (value) 1 else 0)
        }

        fun writeEnum(fieldNumber: Int, value: Int, writeDefault: Boolean = false) {
            writeInt32(fieldNumber, value, writeDefault)
        }

        fun writeBytes(fieldNumber: Int, value: ByteArray, writeDefault: Boolean = false) {
            if (!writeDefault && value.isEmpty()) return
            writeTag(fieldNumber, WIRE_LENGTH_DELIMITED)
            writeVarint(value.size.toLong())
            out.write(value)
        }

        fun writeString(fieldNumber: Int, value: String, writeDefault: Boolean = false) {
            if (!writeDefault && value.isEmpty()) return
            writeBytes(fieldNumber, value.toByteArray(StandardCharsets.UTF_8), writeDefault)
        }

        fun writeMessage(fieldNumber: Int, writeDefault: Boolean = false, block: Builder.() -> Unit) {
            val nested = Builder().apply(block).toByteArray()
            writeBytes(fieldNumber, nested, writeDefault)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    const val WIRE_VARINT = 0
    const val WIRE_FIXED64 = 1
    const val WIRE_LENGTH_DELIMITED = 2
    const val WIRE_FIXED32 = 5
}

class ProtobufReader(private val data: ByteArray) {
    private var pos = 0

    data class Field(
        val number: Int,
        val wireType: Int,
        val varintValue: Long = 0L,
        val bytesValue: ByteArray = EMPTY_BYTES,
    ) {
        fun asString(): String = String(bytesValue, StandardCharsets.UTF_8)
        fun asInt(): Int = varintValue.toInt()
        fun asLong(): Long = varintValue
        fun asBoolean(): Boolean = varintValue != 0L
        fun asMessage(): ProtobufReader = ProtobufReader(bytesValue)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Field) return false
            return number == other.number &&
                wireType == other.wireType &&
                varintValue == other.varintValue &&
                bytesValue.contentEquals(other.bytesValue)
        }

        override fun hashCode(): Int {
            var result = number
            result = 31 * result + wireType
            result = 31 * result + varintValue.hashCode()
            result = 31 * result + bytesValue.contentHashCode()
            return result
        }
    }

    fun readAllFields(): List<Field> {
        val fields = mutableListOf<Field>()
        while (pos < data.size) {
            val tag = readVarint()
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            require(fieldNumber > 0) { "Invalid protobuf field number: $fieldNumber" }
            when (wireType) {
                ProtobufWriter.WIRE_VARINT -> {
                    fields.add(Field(fieldNumber, wireType, varintValue = readVarint()))
                }
                ProtobufWriter.WIRE_FIXED64 -> {
                    ensureAvailable(8)
                    val bytes = data.copyOfRange(pos, pos + 8)
                    pos += 8
                    fields.add(Field(fieldNumber, wireType, bytesValue = bytes))
                }
                ProtobufWriter.WIRE_LENGTH_DELIMITED -> {
                    val length = readVarint().toInt()
                    require(length >= 0) { "Negative length-delimited field length: $length" }
                    ensureAvailable(length)
                    val bytes = data.copyOfRange(pos, pos + length)
                    pos += length
                    fields.add(Field(fieldNumber, wireType, bytesValue = bytes))
                }
                ProtobufWriter.WIRE_FIXED32 -> {
                    ensureAvailable(4)
                    val bytes = data.copyOfRange(pos, pos + 4)
                    pos += 4
                    fields.add(Field(fieldNumber, wireType, bytesValue = bytes))
                }
                else -> error("Unsupported protobuf wire type: $wireType")
            }
        }
        return fields
    }

    fun readFieldMap(): Map<Int, List<Field>> = readAllFields().groupBy { it.number }

    private fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            ensureAvailable(1)
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        error("Malformed protobuf varint (exceeds 64 bits)")
    }

    private fun ensureAvailable(count: Int) {
        require(pos + count <= data.size && count >= 0) {
            "Truncated protobuf message at offset $pos (need $count, size ${data.size})"
        }
    }

    companion object {
        val EMPTY_BYTES = ByteArray(0)
    }
}
