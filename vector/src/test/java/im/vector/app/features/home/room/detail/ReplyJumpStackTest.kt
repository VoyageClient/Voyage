/*
 * Copyright 2026 Voyage Client
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 * Please see LICENSE files in the repository root for full details.
 */

package im.vector.app.features.home.room.detail

import org.amshove.kluent.shouldBe
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test

class ReplyJumpStackTest {

    private val stack = ReplyJumpStack()

    private fun jump(source: String?, target: String, chain: Boolean = true, exact: Boolean = true) {
        stack.capture(source, target, chain)
        stack.onNavigate(target)
        stack.onLanded(target, exact)
    }

    @Test
    fun `chain mode returns through every hop in reverse`() {
        jump("\$a", "\$b")
        jump("\$b", "\$d")

        stack.pop() shouldBeEqualTo "\$b"
        stack.pop() shouldBeEqualTo "\$a"
        stack.pop() shouldBe null
    }

    @Test
    fun `chain mode keeps a hop taken after scrolling elsewhere`() {
        jump("\$a", "\$b")
        jump("\$c", "\$e")

        stack.pop() shouldBeEqualTo "\$c"
        stack.pop() shouldBeEqualTo "\$a"
    }

    @Test
    fun `jumping to the current top consumes it`() {
        jump("\$a", "\$b")
        jump("\$b", "\$d")
        jump("\$x", "\$b")

        stack.pop() shouldBeEqualTo "\$x"
        stack.pop() shouldBeEqualTo "\$a"
    }

    @Test
    fun `single mode keeps only the last source`() {
        jump("\$a", "\$b", chain = false)
        jump("\$b", "\$d", chain = false)

        stack.pop() shouldBeEqualTo "\$b"
        stack.pop() shouldBe null
    }

    @Test
    fun `inexact landing remembers nothing`() {
        jump("\$a", "\$b", exact = false)

        stack.isEmpty shouldBe true
    }

    @Test
    fun `unknown source remembers nothing but keeps the chain`() {
        jump("\$a", "\$b")
        jump(null, "\$d")

        stack.pop() shouldBeEqualTo "\$a"
        stack.pop() shouldBe null
    }

    @Test
    fun `superseded navigation drops the pending capture`() {
        stack.capture("\$a", "\$b", chain = true)
        stack.onNavigate("\$other")
        stack.onLanded("\$b", exact = true)

        stack.isEmpty shouldBe true
    }

    @Test
    fun `dropWhile pops scrolled-past entries until one is kept`() {
        jump("\$a", "\$b")
        jump("\$b", "\$d")
        jump("\$d", "\$f")

        stack.dropWhile { it == "\$d" || it == "\$b" }

        stack.top shouldBeEqualTo "\$a"
    }
}
