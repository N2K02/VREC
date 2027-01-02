package com.vrec.app.backup

/**
 * Local bounded structural scan, before the existing Android JSON parser.
 * Crypto, parsing, file access and atomic publication stay on the managed side.
 * The borrowed bytes never leave the process, and Rust returns only a status.
 */
internal object NativeBackupMetadata {
    const val VALID=0
    const val TOO_DEEP=1
    const val MALFORMED=2
    const val MAX_BYTES=256*1024
    private val available by lazy {
        try { System.loadLibrary("vrec_ogg_integrity"); true }
        catch (_:LinkageError) { false }
        catch (_:SecurityException) { false }
    }
    private external fun envelopeNative(bytes:ByteArray,length:Int):Int
    private val reported=java.util.concurrent.atomic.AtomicBoolean(false)

    fun envelope(bytes:ByteArray,length:Int):Int {
        if(length !in 0..MAX_BYTES||length>bytes.size) return MALFORMED
        if(available && bytes.size<=MAX_BYTES+1) {
            val result=try { envelopeNative(bytes,length) }
                catch (_:LinkageError) {-1}
                catch (_:SecurityException) {-1}
            if(result in VALID..MALFORMED) {
                if(reported.compareAndSet(false,true)) {
                    // Constant backend marker only. Do not log metadata or identifiers.
                    runCatching { android.util.Log.i("VREC","Backup metadata preflight: Rust") }
                }
                return result
            }
        }
        return managed(bytes,length)
    }

    /** The prior structural preflight, retained for unsupported native linkage. */
    internal fun managed(bytes:ByteArray,length:Int):Int {
        if(length !in 0..MAX_BYTES||length>bytes.size) return MALFORMED
        var nesting=0
        var quoted=false
        var escaped=false
        for(offset in 0 until length) {
            val value=bytes[offset].toInt().toChar()
            if(quoted) {
                if(escaped) escaped=false
                else if(value=='\\') escaped=true
                else if(value=='"') quoted=false
            } else when(value) {
                '"' -> quoted=true
                '{','[' -> if(++nesting>32) return TOO_DEEP
                '}',']' -> if(--nesting<0) return MALFORMED
                ',',':','+','-','.',in '0'..'9',
                'e','E','t','r','u','f','a','l','s','n',' ','\t','\r','\n' -> Unit
                else -> return MALFORMED
            }
        }
        return if(nesting!=0||quoted) MALFORMED else VALID
    }
}
