package app.notulist.android

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** WAV-bestanden: 16 kHz, mono, 16 bit (zoals de Windows-versie aan Gemini geeft). */
object Wav {
    const val RATE = 16000
    const val BYTES_PER_SEC = RATE * 2

    fun header(dataBytes: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + dataBytes); put("WAVE".toByteArray())
        put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(BYTES_PER_SEC)
        putShort(2); putShort(16)
        put("data".toByteArray()); putInt(dataBytes)
    }.array()

    /** Zet de lengtes in de kop goed (na een onderbroken opname staan ze nog op 0). */
    fun fix(f: File) {
        if (!f.exists() || f.length() < 44) return
        RandomAccessFile(f, "rw").use { r ->
            val data = (r.length() - 44).toInt()
            r.seek(0)
            r.write(header(data))
        }
    }

    class Writer(val file: File) {
        private val raf = RandomAccessFile(file, "rw").apply { setLength(0); write(header(0)) }
        var bytes = 0L
            private set

        fun write(buf: ByteArray, n: Int) {
            raf.write(buf, 0, n)
            bytes += n
        }

        fun close() {
            raf.seek(0)
            raf.write(header(bytes.toInt()))
            raf.close()
        }
    }
}
