package com.visualzyzy.chuxingdazi.a11y.nodes

import org.junit.Test

class T08CreateTripNodeTest : StandardNodeTest() {
    @Test
    fun createsDatedTripAndFindsItAgain() {
        requireIsolatedTripEnvironment()
        requireFictionalFixtures()
        val name = fictionalTripValue(fixtureArg("t08Trip"), "t08Trip")
        val sampleMonth = TripDay.today().iso.substringBeforeLast('-').takeIf { sampleSet == "T08" }
        val dates = TripDates(
            TripDay.parse(sampleMonth?.let { "$it-18" } ?: fixtureArg("t08Start"), "t08Start"),
            TripDay.parse(sampleMonth?.let { "$it-19" } ?: fixtureArg("t08End"), "t08End"),
        )
        val flow = TripFlowNodes(nodes)

        launchApp()
        flow.openTripList()
        flow.createTrip(name, dates)
        flow.backFromTimeline()
        flow.openTrip(name, dates, points = 0, segments = 0)
    }
}
