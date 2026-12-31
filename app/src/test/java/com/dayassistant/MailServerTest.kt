package com.dayassistant

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Properties
import javax.mail.Flags
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart

/** Runs the app's real mail-reading code against a real IMAP server started inside the test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MailServerTest {
    @Test fun readsMailWithoutChangingIt() {
        val g = GreenMail(ServerSetup(0, "127.0.0.1", "imap")); g.start()
        try {
            val u = g.setUser("me@x.com", "me@x.com", "abcdabcdabcdabcd"); val ses = Session.getInstance(Properties())
            fun msg(sub: String, f: MimeMessage.() -> Unit) = MimeMessage(ses).apply { setFrom(InternetAddress("Rahul@Client.com", "Rahul")); subject = sub; f(); saveChanges() }
            u.deliver(msg("Plain") { setText("Send it by Friday") })
            u.deliver(msg("Html") { setContent("<style>p{}</style><p>Pay &amp; reply</p>", "text/html; charset=utf-8"); setHeader("List-Unsubscribe", "<x>") })
            u.deliver(msg("Both") { setContent(MimeMultipart("alternative").apply {
                addBodyPart(MimeBodyPart().apply { setText("తెలుగు text", "utf-8") }); addBodyPart(MimeBodyPart().apply { setContent("<b>html</b>", "text/html") }) }) })
            u.deliver(msg("Long") { setText("word ".repeat(2000)) })
            fun get(limit: Int, pass: String = "abcd abcd abcd abcd", known: (String) -> Boolean = { false }) =
                Gmail.fetch("me@x.com", pass, 3, limit, "127.0.0.1", g.imap.port, "imap", known = known)
            val (all, more) = get(10)
            val by = all.associateBy { it.subject }
            assertEquals(4, all.size); assertEquals(0, more)
            assertEquals("Send it by Friday", by["Plain"]!!.body); assertEquals("rahul@client.com", by["Plain"]!!.address); assertFalse(by["Plain"]!!.bulk)
            assertEquals("Pay & reply", by["Html"]!!.body); assertTrue(by["Html"]!!.bulk)
            assertEquals("తెలుగు text", by["Both"]!!.body); assertTrue(by["Long"]!!.cut)
            assertTrue(g.managers.imapHostManager.getInbox(u).messages.none { it.flags.contains(Flags.Flag.SEEN) })
            assertEquals(2, get(2).second)
            assertTrue(get(10) { id -> all.any { it.id == id } }.first.isEmpty())
            Gmail.check("me@x.com", "abcdabcdabcdabcd", "127.0.0.1", g.imap.port, "imap")
            assertThrows(javax.mail.AuthenticationFailedException::class.java) { Gmail.check("me@x.com", "wrong", "127.0.0.1", g.imap.port, "imap") }
            assertThrows(javax.mail.AuthenticationFailedException::class.java) { get(10, "wrong") }
        } finally { g.stop() }
    }
}
