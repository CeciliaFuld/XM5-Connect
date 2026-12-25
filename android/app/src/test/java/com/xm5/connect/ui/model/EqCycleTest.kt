package com.xm5.connect.ui.model

import com.xm5.connect.model.EqPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EqCycleTest {
    private val builtins = EqPreset.entries.map { Preset(it.name, it.name, it) }
    private val named = Preset("saved", "Saved EQ", curve = listOf(1, 2, 3, 4, 5, -2))

    @Test fun cyclesEveryVisibleEntryOnceIncludingNamedCurves() {
        val entries = builtins.map { it.copy(hidden = it.builtin == EqPreset.BRIGHT) } +
            listOf(named, named.copy(id = "hidden", hidden = true), named.copy(id = "sameCurve"))
        val visible = entries.filterNot { it.hidden }
        val cycle = generateSequence(visible.first()) { entries.nextVisibleAfter(it.id) }
        assertEquals(visible + visible.first(), cycle.take(visible.size + 1).toList())
    }

    @Test fun startsAfterHiddenCurrentAndWrapsPastHiddenItems() {
        val entries = builtins.map { it.copy(hidden = it.builtin != EqPreset.EXCITED) } + named
        assertEquals(named, entries.nextVisibleAfter(EqPreset.VOCAL.name))
        assertEquals(EqPreset.EXCITED, entries.nextVisibleAfter(named.id)?.builtin)
        assertEquals(EqPreset.EXCITED, entries.nextVisibleAfter("removed")?.builtin)
    }

    @Test fun noAlternativeDoesNotWriteToTheHeadphones() {
        assertNull(emptyList<Preset>().nextVisibleAfter("removed"))
        assertNull(builtins.map { it.copy(hidden = true) }.nextVisibleAfter("OFF"))
        assertNull(listOf(named).nextVisibleAfter(named.id))
    }
}
