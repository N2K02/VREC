package com.vrec.app.backup

import org.junit.Assert.*
import org.junit.Test

class NativeBackupMetadataTest {
    @Test fun previousManagedPreflightAndDispatcherPreserveDepthAndQuotes() {
        val fixtures=mapOf(
            "{}" to NativeBackupMetadata.VALID,
            """{"s":"😀 [ {} \" quote"}""" to NativeBackupMetadata.VALID,
            "[".repeat(32)+"]".repeat(32) to NativeBackupMetadata.VALID,
            "[".repeat(33) to NativeBackupMetadata.TOO_DEEP,
            "{/*x*/}" to NativeBackupMetadata.MALFORMED,
            "{'x':1}" to NativeBackupMetadata.MALFORMED,
            "\"unterminated" to NativeBackupMetadata.MALFORMED,
            // Existing structural preflight deliberately does not parse JSON.
            "{]" to NativeBackupMetadata.VALID
        )
        for((text,expected) in fixtures){
            val bytes=text.toByteArray()
            assertEquals(expected,NativeBackupMetadata.managed(bytes,bytes.size))
            assertEquals(expected,NativeBackupMetadata.envelope(bytes,bytes.size))
        }
    }
    @Test fun validatesLengthWithoutReadingUnusedTail() {
        val bytes="{} garbage".toByteArray()
        assertEquals(NativeBackupMetadata.VALID,NativeBackupMetadata.envelope(bytes,2))
        assertEquals(NativeBackupMetadata.MALFORMED,NativeBackupMetadata.envelope(bytes,bytes.size))
        assertEquals(NativeBackupMetadata.MALFORMED,NativeBackupMetadata.envelope(bytes,-1))
        assertEquals(NativeBackupMetadata.MALFORMED,NativeBackupMetadata.envelope(bytes,bytes.size+1))
    }
}
