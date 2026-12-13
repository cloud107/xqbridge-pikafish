package com.local.xqbridge

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Minimal Tars/JCE encoder & decoder preserving raw ByteArray for string fields
 * (needed because Tiantian Xiangqi stores binary `sSecKey` and Zlib `sZipData` in JCE string tags).
 */
class JceWriter {
    private val out = ByteArrayOutputStream()

    private fun writeHead(type: Int, tag: Int) {
        if (tag < 15) {
            out.write((tag shl 4) or (type and 0x0F))
        } else {
            out.write((15 shl 4) or (type and 0x0F))
            out.write(tag and 0xFF)
        }
    }

    fun writeInt(tag: Int, value: Long) {
        when {
            value == 0L -> writeHead(12, tag)
            value in Byte.MIN_VALUE..Byte.MAX_VALUE -> {
                writeHead(0, tag)
                out.write(value.toInt() and 0xFF)
            }
            value in Short.MIN_VALUE..Short.MAX_VALUE -> {
                writeHead(1, tag)
                out.write((value.toInt() shr 8) and 0xFF)
                out.write(value.toInt() and 0xFF)
            }
            value in Int.MIN_VALUE..Int.MAX_VALUE -> {
                writeHead(2, tag)
                val v = value.toInt()
                out.write((v ushr 24) and 0xFF)
                out.write((v ushr 16) and 0xFF)
                out.write((v ushr 8) and 0xFF)
                out.write(v and 0xFF)
            }
            else -> {
                writeHead(3, tag)
                for (shift in 56 downTo 0 step 8) {
                    out.write(((value ushr shift) and 0xFFL).toInt())
                }
            }
        }
    }

    fun writeInt(tag: Int, value: Int) = writeInt(tag, value.toLong())

    fun writeString(tag: Int, s: String) {
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size < 256) {
            writeHead(6, tag)
            out.write(bytes.size)
        } else {
            writeHead(7, tag)
            val n = bytes.size
            out.write((n ushr 24) and 0xFF)
            out.write((n ushr 16) and 0xFF)
            out.write((n ushr 8) and 0xFF)
            out.write(n and 0xFF)
        }
        out.write(bytes)
    }

    fun writeBytes(tag: Int, bytes: ByteArray) {
        writeHead(13, tag)
        writeHead(0, 0)
        writeInt(0, bytes.size)
        out.write(bytes)
    }

    fun writeStruct(tag: Int, block: (JceWriter) -> Unit) {
        writeHead(10, tag)
        block(this)
        writeHead(11, 0)
    }

    fun writeLongList(tag: Int, list: List<Long>) {
        writeHead(9, tag)
        writeInt(0, list.size)
        for (v in list) {
            writeInt(0, v)
        }
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

data class JceStruct(val fields: Map<Int, Any>) {
    fun getLong(tag: Int, default: Long = 0L): Long = when (val v = fields[tag]) {
        is Number -> v.toLong()
        else -> default
    }

    fun getInt(tag: Int, default: Int = 0): Int = getLong(tag, default.toLong()).toInt()

    fun getBytes(tag: Int): ByteArray = when (val v = fields[tag]) {
        is ByteArray -> v
        else -> ByteArray(0)
    }

    fun getString(tag: Int): String = getBytes(tag).toString(StandardCharsets.UTF_8)

    fun getStruct(tag: Int): JceStruct? = fields[tag] as? JceStruct

    @Suppress("UNCHECKED_CAST")
    fun getMap(tag: Int): Map<Any, Any> = (fields[tag] as? Map<Any, Any>) ?: emptyMap()
}

class JceReader(private val data: ByteArray, startOffset: Int = 0) {
    private var off = startOffset

    private fun readHead(): Pair<Int, Int> {
        val b = data[off++].toInt() and 0xFF
        val type = b and 0x0F
        var tag = (b ushr 4) and 0x0F
        if (tag == 15) {
            tag = data[off++].toInt() and 0xFF
        }
        return type to tag
    }

    private fun readValue(type: Int): Any {
        return when (type) {
            0 -> data[off++].toLong()
            1 -> {
                val v = ((data[off].toInt() shl 8) or (data[off + 1].toInt() and 0xFF)).toShort()
                off += 2
                v.toLong()
            }
            2 -> {
                val v = ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).int
                off += 4
                v.toLong()
            }
            3 -> {
                val v = ByteBuffer.wrap(data, off, 8).order(ByteOrder.BIG_ENDIAN).long
                off += 8
                v
            }
            4 -> {
                val v = ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).float
                off += 4
                v
            }
            5 -> {
                val v = ByteBuffer.wrap(data, off, 8).order(ByteOrder.BIG_ENDIAN).double
                off += 8
                v
            }
            6 -> {
                val n = data[off++].toInt() and 0xFF
                val raw = data.copyOfRange(off, off + n)
                off += n
                raw
            }
            7 -> {
                val n = ByteBuffer.wrap(data, off, 4).order(ByteOrder.BIG_ENDIAN).int
                off += 4
                val raw = data.copyOfRange(off, off + n)
                off += n
                raw
            }
            8 -> {
                val (sizeType, _) = readHead()
                val size = (readValue(sizeType) as Number).toInt()
                val map = LinkedHashMap<Any, Any>(size)
                repeat(size) {
                    val (kt, _) = readHead()
                    val k = readValue(kt)
                    val (vt, _) = readHead()
                    val v = readValue(vt)
                    map[k] = v
                }
                map
            }
            9 -> {
                val (sizeType, _) = readHead()
                val size = (readValue(sizeType) as Number).toInt()
                val list = ArrayList<Any>(size)
                repeat(size) {
                    val (et, _) = readHead()
                    list.add(readValue(et))
                }
                list
            }
            10 -> readStruct()
            12 -> 0L
            13 -> {
                val (elemType, _) = readHead()
                if (elemType != 0) throw IllegalArgumentException("Unexpected simple_list elem type: $elemType")
                val (lenType, _) = readHead()
                val n = (readValue(lenType) as Number).toInt()
                val raw = data.copyOfRange(off, off + n)
                off += n
                raw
            }
            else -> throw IllegalArgumentException("Unknown JCE type $type at offset ${off - 1}")
        }
    }

    fun readStruct(): JceStruct {
        val map = LinkedHashMap<Int, Any>()
        while (off < data.size) {
            val (type, tag) = readHead()
            if (type == 11) break
            map[tag] = readValue(type)
        }
        return JceStruct(map)
    }
}
