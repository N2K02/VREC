package com.vrec.app.transcript

/** One bounded primitive batch per call review. No original text crosses JNI. */
internal object NativeInsightRanker {
    private const val MAX_SENTENCES = 4096
    private const val MAX_TERMS = 65536
    private val available by lazy {
        try {
            System.loadLibrary("vrec_ogg_integrity")
            true
        } catch (_: LinkageError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
    private external fun rankNative(offsets: IntArray, terms: IntArray, scores: DoubleArray, output: IntArray): Int

    fun rank(rows: List<Set<String>>, scores: DoubleArray): IntArray? {
        if (!available || rows.size > MAX_SENTENCES || scores.size != rows.size) return null
        var total = 0
        for (row in rows) {
            if (row.size > MAX_TERMS - total) return null
            total += row.size
        }
        val offsets = IntArray(rows.size + 1)
        val terms = IntArray(total)
        val ids = HashMap<String, Int>()
        var used = 0
        rows.forEachIndexed { index, row ->
            offsets[index] = used
            for (word in row) {
                terms[used++] = ids.getOrPut(word) { ids.size }
            }
            java.util.Arrays.sort(terms, offsets[index], used)
        }
        offsets[rows.size] = used
        val result = IntArray(3)
        val count = try {
            rankNative(offsets, terms, scores, result)
        } catch (_: LinkageError) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        if (count !in 0..result.size) return null
        val picked = result.copyOf(count)
        if (picked.any { it !in rows.indices || !scores[it].isFinite() } ||
            (1 until picked.size).any { picked[it-1] >= picked[it] }) return null
        return picked
    }
}
