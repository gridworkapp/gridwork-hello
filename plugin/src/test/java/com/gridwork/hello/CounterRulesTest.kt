// An example test. Run it with: ./gradlew testReleaseUnitTest
package com.gridwork.hello

import org.junit.Assert.assertEquals
import org.junit.Test

class CounterRulesTest {
    @Test fun addsTheStep() = assertEquals(8, nextCount(3, 5))

    @Test fun startsAgainPastTheMaximum() = assertEquals(0, nextCount(MAX_COUNT, 1))
}
