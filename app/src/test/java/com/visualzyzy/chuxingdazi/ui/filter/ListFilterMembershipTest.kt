package com.visualzyzy.chuxingdazi.ui.filter

import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ListFilterMembershipTest {
    @Test
    fun waitsForEverySelectedListAndUpdatesTheUnion() = runTest {
        val home = Channel<Set<String>>(Channel.UNLIMITED)
        val travel = Channel<Set<String>>(Channel.UNLIMITED)
        val relations = mapOf("home" to home, "travel" to travel)
        val states = mutableListOf<ListFilterMembership>()
        val collection = launch {
            observeListFilterMembership(relations.keys) { relations.getValue(it).receiveAsFlow() }
                .toList(states)
        }

        home.send(setOf("park", "cafe"))
        runCurrent()
        assertEquals(listOf(ListFilterMembership.Loading), states)

        travel.send(setOf("cafe", "station"))
        runCurrent()
        assertEquals(ListFilterMembership.Ready(setOf("park", "cafe", "station")), states.last())

        home.send(emptySet())
        runCurrent()
        assertEquals(ListFilterMembership.Ready(setOf("cafe", "station")), states.last())
        collection.cancel()
    }

    @Test
    fun stopsShowingPreviousMembersAfterFailureAndCanRetry() = runTest {
        val relation = Channel<Set<String>>(Channel.UNLIMITED)
        val states = mutableListOf<ListFilterMembership>()
        val collection = launch {
            observeListFilterMembership(setOf("home")) { relation.receiveAsFlow() }.toList(states)
        }
        relation.send(setOf("park"))
        runCurrent()
        assertEquals(ListFilterMembership.Ready(setOf("park")), states.last())

        relation.close(IOException())
        collection.join()
        assertEquals(ListFilterMembership.Failed, states.last())

        val retried = observeListFilterMembership(setOf("home")) {
            flowOf(emptySet())
        }.toList()
        assertEquals(listOf(ListFilterMembership.Loading, ListFilterMembership.Ready(emptySet())), retried)
    }
}
