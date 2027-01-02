package com.vrec.app.ui

import com.vrec.app.recording.CallDirection
import com.vrec.app.recording.Recording
import java.util.Locale

internal enum class RecordingFilter(val mask:Int) {
    ALL(0), INCOMING(1), OUTGOING(2), VOIP(4), FAVORITES(8), SILENT(16)
}
internal enum class RecordingSort { NEWEST, OLDEST, LONGEST, LARGEST, NAME }

/**
 * One immutable recording snapshot, built with the existing IO library read.
 * Numeric rankings are calculated once, not re-sorted on every search/filter.
 * The small result cache belongs to this snapshot only (UI thread), and contains
 * row indices. Kotlin owns text matching, locale/name ordering and actual files.
 * No raw call metadata or object references cross JNI.
 */
internal class RecordingLibraryIndex(val recordings:List<Recording>, preferNative:Boolean=true) {
    private fun mask(rec:Recording):Int {
        val flow=RecordingListLabels.flowDirection(rec.direction,rec.callFlowDirection)
        return (if(flow==CallDirection.INCOMING)1 else if(flow==CallDirection.OUTGOING)2 else 0) or
            (if(rec.direction==CallDirection.VOIP)4 else 0) or
            (if(rec.favorite)8 else 0) or (if(rec.silent)16 else 0)
    }
    private val flags=if(recordings.size<=NativeRecordingLibraryIndex.MAX_ROWS)
        IntArray(recordings.size){mask(recordings[it])} else null
    private val nativeOrders=if(preferNative && recordings.size in 1..NativeRecordingLibraryIndex.MAX_ROWS)
        NativeRecordingLibraryIndex.rank(LongArray(recordings.size*3){i->
            val row=recordings[i/3]
            when(i%3){0->row.startedAt;1->row.durationMs;else->row.sizeBytes}
        }) else null
    private val useNativeFilter=preferNative && nativeOrders!=null
    private val cachedOrders=HashMap<RecordingSort,IntArray>()
    private val filtered=java.util.LinkedHashMap<Pair<RecordingFilter,RecordingSort>,IntArray>(8,0.75f,true)

    // Numeric rankings are stable even for tied negative/overflow-range
    // timestamps. Name sort continues to use exact JVM lowercase/UTF-16 order.
    private fun order(sort:RecordingSort):IntArray = cachedOrders.getOrPut(sort){
        if(sort!=RecordingSort.NAME && nativeOrders!=null) nativeOrders[sort.ordinal]
        else when(sort){
            RecordingSort.NEWEST->recordings.indices.sortedByDescending{recordings[it].startedAt}
            RecordingSort.OLDEST->recordings.indices.sortedBy{recordings[it].startedAt}
            RecordingSort.LONGEST->recordings.indices.sortedByDescending{recordings[it].durationMs}
            RecordingSort.LARGEST->recordings.indices.sortedByDescending{recordings[it].sizeBytes}
            RecordingSort.NAME->{
                val names=recordings.map{it.displayName.lowercase(Locale.getDefault())}
                recordings.indices.sortedBy{names[it]}
            }
        }.toIntArray()
    }

    fun visible(filter:RecordingFilter, sort:RecordingSort, matches:(Recording)->Boolean):List<Recording>{
        val masks=flags
        if(masks==null){
            // Oversized libraries remain complete and use the former managed
            // on-demand ordering, with no retained index allocation.
            val matching=recordings.filter{(filter==RecordingFilter.ALL||mask(it) and filter.mask!=0)&&matches(it)}
            return when(sort){
                RecordingSort.NEWEST->matching.sortedByDescending{it.startedAt}
                RecordingSort.OLDEST->matching.sortedBy{it.startedAt}
                RecordingSort.LONGEST->matching.sortedByDescending{it.durationMs}
                RecordingSort.LARGEST->matching.sortedByDescending{it.sizeBytes}
                RecordingSort.NAME->matching.sortedBy{it.displayName.lowercase(Locale.getDefault())}
            }
        }
        val ids=filtered.getOrPut(filter to sort){
            val ordered=order(sort)
            if(filter==RecordingFilter.ALL) ordered else
                (if(useNativeFilter) NativeRecordingLibraryIndex.filter(ordered,masks,filter.mask)
                    else null) ?: ordered.filter{masks[it] and filter.mask != 0}.toIntArray()
        }
        // Retain at most eight filter/order combinations; the four numeric
        // rankings and lazily-built name order are reused across searches.
        while(filtered.size>8) filtered.remove(filtered.keys.first())
        return buildList {
            for(id in ids){
                val rec=recordings[id]
                if(matches(rec)) add(rec)
            }
        }
    }
}

internal object NativeRecordingLibraryIndex {
    const val MAX_ROWS=16384
    private val available by lazy {
        try { System.loadLibrary("vrec_ogg_integrity"); true }
        catch (_:LinkageError){false}
        catch (_:SecurityException){false}
    }
    private external fun rankNative(keys:LongArray,output:IntArray):Int
    private external fun filterNative(order:IntArray,flags:IntArray,required:Int,output:IntArray):Int
    private val rankReported=java.util.concurrent.atomic.AtomicBoolean(false)
    private val filterReported=java.util.concurrent.atomic.AtomicBoolean(false)

    fun rank(keys:LongArray):Array<IntArray>? {
        val n=keys.size/3
        if(!available||keys.size%3!=0||n !in 1..MAX_ROWS)return null
        val flat=IntArray(n*4)
        val used=try{rankNative(keys,flat)}
            catch (_:LinkageError){return null}
            catch (_:SecurityException){return null}
        if(used!=flat.size)return null
        val orders=Array(4){k->flat.copyOfRange(k*n,(k+1)*n)}
        for((k,order) in orders.withIndex()){
            val seen=BooleanArray(n)
            val col=when(k){0,1->0;2->1;else->2}
            var previous=-1
            for(id in order){
                if(id !in 0 until n||seen[id])return null
                seen[id]=true
                if(previous>=0){
                    val a=keys[previous*3+col];val b=keys[id*3+col]
                    if((k==1&&a>b)||(k!=1&&a<b)||(a==b&&previous>=id))return null
                }
                previous=id
            }
        }
        if(rankReported.compareAndSet(false,true)) runCatching {
            android.util.Log.i("VREC","Recording library numeric index: Rust")
        }
        return orders
    }

    fun filter(order:IntArray,flags:IntArray,required:Int):IntArray? {
        if(!available||order.size!=flags.size||order.size>MAX_ROWS||
            required !in setOf(0,1,2,4,8,16))return null
        val out=IntArray(order.size)
        val used=try{filterNative(order,flags,required,out)}
            catch (_:LinkageError){return null}
            catch (_:SecurityException){return null}
        if(used !in 0..out.size)return null
        // Fail closed if linkage or result is invalid. Validate order, exact
        // membership and completeness; this is done once per filter/sort pair.
        var expected=0
        for(id in order){
            if(id !in flags.indices)return null
            if(required==0||flags[id] and required!=0){
                if(expected>=used||out[expected++]!=id)return null
            }
        }
        if(expected!=used)return null
        if(filterReported.compareAndSet(false,true))runCatching{
            android.util.Log.i("VREC","Recording library filter index: Rust")
        }
        return out.copyOf(used)
    }
}
