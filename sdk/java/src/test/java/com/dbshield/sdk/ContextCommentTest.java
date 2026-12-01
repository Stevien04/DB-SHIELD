package com.dbshield.sdk;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ContextCommentTest {
    @Test
    void rendersTheCommentTheAgentReads() {
        assertEquals("/* dbshield: usuario='maria@empresa.com', ip='190.45.1.2', ruta='/buscar' */ ",
                ContextComment.render(new AppContext("maria@empresa.com", "190.45.1.2", "/buscar")));
        assertEquals("/* dbshield: ip='2001:db8::1' */ ", ContextComment.render(new AppContext(null, "2001:db8::1", null)));
        assertEquals("", ContextComment.render(new AppContext(null, null, null)));
        assertEquals("", ContextComment.render(null));
    }

    @Test
    void valuesCannotEscapeTheComment() {
        String c = ContextComment.render(new AppContext("x*/ DROP TABLE t; /*", "1.1.1.1", "/a?b={c}\\'"));
        assertEquals("/* dbshield: usuario='x_/ DROP TABLE t_ /_', ip='1.1.1.1', ruta='/a_b=_c__''' */ ", c);
        assertEquals(1, c.split("\\*/", -1).length - 1, "solo un cierre de comentario");
        assertFalse(ContextComment.render(new AppContext("/*!50000 UNION*/", null, null)).contains("/*!"));
        assertEquals("/* dbshield: usuario='o''brien' */ ", ContextComment.render(new AppContext("o'brien", null, null)));
        assertEquals("/* dbshield: usuario='ab' */ ", ContextComment.render(new AppContext("a\nb\u0000", null, null)));
    }

    @Test
    void badIpsAreDropped() {
        assertEquals("", ContextComment.render(new AppContext(null, "1.1.1.1' OR '1", null)));
        assertEquals("", ContextComment.render(new AppContext(null, "localhost", null)));
        assertEquals("", ContextComment.render(new AppContext(null, "abcd", null)));
    }

    @Test
    void longValuesAreCut() {
        String c = ContextComment.render(new AppContext("u".repeat(1000), null, null)); // + las 2 de "usuario"
        assertEquals(ContextComment.MAX_VALUE + 2, c.chars().filter(ch -> ch == 'u').count());
    }

    @Test
    void contextIsPerThreadAndRestored() throws Exception {
        assertNull(DbShieldContext.current());
        try (var outer = DbShieldContext.open("ana", null, null)) {
            try (var inner = DbShieldContext.open("luis", null, null)) {
                assertEquals("luis", DbShieldContext.current().user());
            }
            assertEquals("ana", DbShieldContext.current().user());
            String[] seen = new String[2];
            Thread plain = new Thread(() -> seen[0] = String.valueOf(DbShieldContext.current()));
            Thread wrapped = new Thread(DbShieldContext.wrap(() -> seen[1] = DbShieldContext.current().user()));
            plain.start();
            wrapped.start();
            plain.join();
            wrapped.join();
            assertEquals("null", seen[0]);
            assertEquals("ana", seen[1]);
        }
        assertNull(DbShieldContext.current());
    }
}
