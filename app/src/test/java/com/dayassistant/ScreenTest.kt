package com.dayassistant

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class ScreenTest {
    private val now = LocalDateTime.of(2026, 12, 30, 10, 45)
    private fun them(t: String, at: String) = listOf(Bit("message_text", t, 40, 600), Bit("date", at, 610, 700))
    private fun me(t: String, at: String) = listOf(Bit("message_text", t, 500, 950), Bit("date", at, 955, 1000), Bit("status", "", 1000, 1040))
    private fun day(t: String) = listOf(Bit("divider", t, 450, 630))
    private fun screen(vararg b: List<Bit>, chat: String = "Ravi") = ChatScreens.read(listOf(Bit("conversation_contact_name", chat, 100, 400), Bit("conversation_contact_status", "last seen today at 10:41 am", 100, 400)) + b.toList().flatten() + Bit("entry", "", 0, 900), 1080)!!

    @Test fun onlyNewMessagesAreTaken() {
        val s = ChatSession("Ravi")
        assertTrue(s.fresh(screen(them("Old message", "9:00 am"), me("Old reply", "9:01 am")), now).isEmpty()) // unknown day: not guessed
        val n = s.fresh(screen(them("Old message", "9:00 am"), me("Old reply", "9:01 am"), them("Logo ready?", "10:43 am"), me("I will send it tomorrow", "10:44\u202Fam")), now)
        assertEquals(listOf("Ravi: Logo ready?", "Me: I will send it tomorrow"), n.map { "${it.who}: ${it.text}" })
        assertEquals(now.withMinute(44), n[1].at)
        assertTrue(s.fresh(screen(them("Very old", "8:00 am"), them("Old message", "9:00 am")), now).isEmpty()) // scrolled up
    }
    @Test fun dayLabelsAreUsed() {
        val n = ChatSession("Ravi").fresh(screen(day("Yesterday"), them("Old", "9:00 pm"), day("Today"), them("New", "10:00 am")), now)
        assertEquals(listOf("New"), n.map { it.text })
    }
    @Test fun messageSayingTodayIsNotADayLabel() =
        assertTrue(ChatSession("Ravi").fresh(screen(them("Today", "9:00 am"), them("Old", "9:01 am")), now).isEmpty())
    @Test fun groupsAndUnknownScreens() {
        val g = screen(day("Today"), listOf(Bit("name_in_group_tv", "Asha", 40, 200)) + them("Call at 5", "10:00 am"), chat = "Team")
        assertTrue(g.group); assertEquals("Asha", ChatSession("Team").fresh(g, now)[0].who)
        assertNull(ChatScreens.read(listOf(Bit("entry", "", 0, 900)), 1080))
    }
    @Test fun finishedWords() {
        fun f(t: String) = Chats.finished(listOf(ChatMessage("R", "Me", t, now, false)))
        listOf("Sent it", "Logo pampinchanu", "bhej diya bhai", "All done").forEach { assertNotNull(it, f(it)) }
        listOf("Will be done tomorrow", "Is it done?", "Not sent yet", "ok").forEach { assertNull(it, f(it)) }
        assertNull(Chats.finished(listOf(ChatMessage("R", "R", "Sent it", now, false))))
    }
}
