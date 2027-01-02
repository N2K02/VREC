package com.vrec.app.ui

import com.vrec.app.recording.CallDirection
import com.vrec.app.recording.Recording
import java.io.File
import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class RecordingLibraryIndexTest {
    private fun rows(n:Int):List<Recording>{
        val rng=Random(89)
        val names=listOf("Ångström","İ","Σ","ı","😀","Alpha","alpha")
        return List(n){i->
            val direction=CallDirection.entries.random(rng)
            Recording(file=File("synthetic-$i.ogg"),
                startedAt=listOf(Long.MIN_VALUE,Long.MAX_VALUE,0L,1L,2L).random(rng),
                direction=direction, peer=names.random(rng),sourceLabel=null,silent=rng.nextBoolean(),
                durationMs=rng.nextLong(-2,4),sizeBytes=rng.nextLong(0,4),modifiedAt=0L,
                favorite=rng.nextBoolean(),callFlowDirection=listOf("INCOMING","OUTGOING","UNKNOWN",null).random(rng))
        }
    }
    private fun reference(rows:List<Recording>,f:RecordingFilter,s:RecordingSort,
                          match:(Recording)->Boolean):List<Recording>{
        val selected=rows.filter{r->match(r)&&when(f){
            RecordingFilter.ALL->true
            RecordingFilter.INCOMING->RecordingListLabels.flowDirection(r.direction,r.callFlowDirection)==CallDirection.INCOMING
            RecordingFilter.OUTGOING->RecordingListLabels.flowDirection(r.direction,r.callFlowDirection)==CallDirection.OUTGOING
            RecordingFilter.VOIP->r.direction==CallDirection.VOIP
            RecordingFilter.FAVORITES->r.favorite
            RecordingFilter.SILENT->r.silent
        }}
        return when(s){
            RecordingSort.NEWEST->selected.sortedByDescending{it.startedAt}
            RecordingSort.OLDEST->selected.sortedBy{it.startedAt}
            RecordingSort.LONGEST->selected.sortedByDescending{it.durationMs}
            RecordingSort.LARGEST->selected.sortedByDescending{it.sizeBytes}
            RecordingSort.NAME->selected.sortedBy{it.displayName.lowercase(Locale.getDefault())}
        }
    }
    @Test fun cachedQueriesPreserveEveryOriginalFilterAndStableSort(){
        val source=rows(750)
        val index=RecordingLibraryIndex(source)
        val fallback=RecordingLibraryIndex(source,false)
        repeat(3){n->
            for(f in RecordingFilter.entries)for(s in RecordingSort.entries){
                val match:(Recording)->Boolean={r->n==0||r.displayName.contains(if(n==1)"a" else "İ",ignoreCase=true)}
                val expected=reference(source,f,s,match)
                assertEquals(expected,index.visible(f,s,match))
                assertEquals(expected,fallback.visible(f,s,match))
            }
        }
    }
    @Test fun noTruncationAndEmptyLibraryRemainSafe(){
        assertTrue(RecordingLibraryIndex(emptyList()).visible(RecordingFilter.ALL,RecordingSort.NAME){true}.isEmpty())
        val large=rows(NativeRecordingLibraryIndex.MAX_ROWS+1)
        val index=RecordingLibraryIndex(large)
        assertEquals(reference(large,RecordingFilter.ALL,RecordingSort.NEWEST){true},
            index.visible(RecordingFilter.ALL,RecordingSort.NEWEST){true})
        assertEquals(reference(large,RecordingFilter.VOIP,RecordingSort.LARGEST){true},
            index.visible(RecordingFilter.VOIP,RecordingSort.LARGEST){true})
    }
}
