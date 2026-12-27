// The counter's one rule, kept apart from the screens so that it can be tested on your computer
// (see CounterRulesTest). Do the same with your own logic.
package com.gridwork.hello

/** The largest number the counter shows. */
const val MAX_COUNT = 9999

/** The count after one tap: [step] more, starting again at 0 past [MAX_COUNT]. */
fun nextCount(count: Int, step: Int): Int = (count + step).let { if (it > MAX_COUNT) 0 else it }
