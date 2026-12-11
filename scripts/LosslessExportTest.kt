package io.github.akaisin.musickioku

import java.io.ByteArrayOutputStream
import java.io.IOException

fun main() {
    val fixture = ByteArray(45).apply {
        "fLaC".toByteArray().copyInto(this)
        this[7] = 34
        val metadata = (44100 shl 12) or (1 shl 9) or (15 shl 4)
        for (i in 0..3) this[18 + i] = (metadata ushr (24 - 8 * i)).toByte()
        this[42] = 1
        this[43] = 2
        this[44] = 3
    }

    for (length in listOf(fixture.size.toLong(), -1L)) {
        val output = ByteArrayOutputStream()
        LosslessExport.copyFlac(fixture.inputStream(), length, { output })
        check(output.toByteArray().contentEquals(fixture))
    }

    val invalid = fixture.copyOf().apply { this[0] = 0 }
    val invalidFormat = fixture.copyOf().apply { this[7] = 32 }
    var opened = false
    for (bytes in listOf(invalid, invalidFormat, fixture.copyOf(25))) {
        val failure = runCatching {
            LosslessExport.copyFlac(bytes.inputStream(), -1, {
                opened = true
                ByteArrayOutputStream()
            })
        }.exceptionOrNull()
        check(failure is IOException && !opened)
    }

    for (length in listOf(44L, 46L, 2L * 1024 * 1024 * 1024 + 1)) {
        check(runCatching {
            LosslessExport.copyFlac(fixture.inputStream(), length, { ByteArrayOutputStream() })
        }.exceptionOrNull() is IOException)
    }
    val cancelled = IllegalStateException("cancelled")
    check(runCatching {
        LosslessExport.copyFlac(fixture.inputStream(), -1, { error("Opened on cancel") }, { throw cancelled })
    }.exceptionOrNull() === cancelled)
}
