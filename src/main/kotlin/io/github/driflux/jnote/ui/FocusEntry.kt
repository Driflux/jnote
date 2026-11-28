package io.github.driflux.jnote.ui

import java.awt.Component
import javax.swing.SwingUtilities

internal class FocusEntry(private val panel: Component) {
    private var lastInside = false

    fun entered(oldOwner: Component?, newOwner: Component?): Boolean {
        val wasInside = if (oldOwner == null) lastInside else inside(panel, oldOwner)
        val isInside = inside(panel, newOwner)
        lastInside = if (newOwner == null) wasInside else isInside
        return isInside && !wasInside
    }

    companion object {
        fun inside(panel: Component, owner: Component?): Boolean = owner != null && SwingUtilities.isDescendingFrom(owner, panel)
    }
}
