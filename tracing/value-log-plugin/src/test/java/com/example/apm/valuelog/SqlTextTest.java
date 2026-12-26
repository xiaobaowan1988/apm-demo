package com.example.apm.valuelog;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlTextTest {
    private final Masker masker = new Masker("password,token");

    private void masks(String expected, String sql) {
        assertEquals(expected, new SqlText(sql).mask(masker));
    }

    private static void selects(String where, List<Integer> parameters, boolean relaxed, String sql) {
        SqlText.Select select = new SqlText(sql).selectUpdated();
        assertEquals(where, select.where);
        assertEquals(parameters, select.parameters);
        assertEquals(relaxed, select.relaxed);
    }

    private static void rejects(String sql) {
        assertThrows(UnsupportedOperationException.class, () -> new SqlText(sql).selectUpdated(), sql);
    }

    @Test
    void masksOnlyTheSensitiveColumn() {
        masks("UPDATE users SET password = ***, name = 'bob' WHERE id = 4",
            "UPDATE users SET password = 'it''s, x', name = 'bob' WHERE id = 4");
        masks("SELECT id FROM users WHERE `token` = *** AND id = 4", "SELECT id FROM users WHERE `token` = 'a' AND id = 4");
        masks("SELECT password, name FROM users WHERE id = 4", "SELECT password, name FROM users WHERE id = 4");
        masks("INSERT INTO users (id, password, name) VALUES (1, ***, 'a,b'), (2, ***, 'c')",
            "INSERT INTO users (id, password, name) VALUES (1, 'x', 'a,b'), (2, 'y', 'c')");
        masks("INSERT INTO users (id, password) VALUES (1, ***(***, ***))",
            "INSERT INTO users (id, password) VALUES (1, SHA2('x', 256))");
        masks("INSERT INTO users (id, password) VALUES (?, ?)", "INSERT INTO users (id, password) VALUES (?, ?)");
        masks("INSERT INTO events (id, body) VALUES (1, ***)",
            "INSERT INTO events (id, body) VALUES (1, '{\\\"token\\\":\\\"abc\\\"}')");
        masks("UPDATE orders SET note = 'forgot password' WHERE id = 4",
            "UPDATE orders SET note = 'forgot password' WHERE id = 4");
    }

    @Test
    void masksEverythingWhenTheSensitiveValueIsAmbiguous() {
        masks("SELECT * FROM users WHERE password LIKE *** AND id = ***",
            "SELECT * FROM users WHERE password LIKE 'x%' AND id = 4");
        masks("SELECT * FROM users WHERE token IN (***, ***)", "SELECT * FROM users WHERE token IN ('a', 'b')");
        masks("UPDATE users SET password = CONCAT(***, ***) WHERE id = ***",
            "UPDATE users SET password = CONCAT('a', 'b') WHERE id = 4");
        masks("UPDATE users SET password = *** + *** WHERE id = ***", "UPDATE users SET password = 'a' + 'b' WHERE id = 4");
        masks("SELECT * FROM users WHERE *** = password", "SELECT * FROM users WHERE 'x' = password");
        masks("INSERT INTO api_tokens (id, value) VALUES (***, ***)", "INSERT INTO api_tokens (id, value) VALUES (1, 'x')");
        masks("INSERT INTO users VALUES (1, 'x')", "INSERT INTO users VALUES (1, 'x')");
    }

    @Test
    void findsSensitiveColumnsInTheSelectList() {
        assertTrue(new SqlText("SELECT UPPER(password) AS p FROM users").selectsSensitive(masker));
        assertTrue(new SqlText("SELECT p FROM (SELECT password AS p FROM users) t").selectsSensitive(masker));
        assertFalse(new SqlText("SELECT id FROM users WHERE token = 'x'").selectsSensitive(masker));
    }

    @Test
    void derivesTheSelectFromAnUpdate() {
        selects("id = ?", Collections.singletonList(1), false, "UPDATE orders SET remaining = remaining - ?, "
            + "status = IF(remaining = 0, 'FILLED', 'PARTIALLY_FILLED') WHERE id = ?");
        selects("id = 4 AND note = 'a WHERE b; -- c'", Collections.emptyList(), false,
            "update `orders` set status = 'where' where id = 4 and note = 'a WHERE b; -- c';");
        selects("id BETWEEN ? AND ? AND side IN (?, ?)", Arrays.asList(1, 2, 3, 4), false,
            "UPDATE orders SET qty = ? WHERE id BETWEEN ? AND ? AND side IN (?, ?)");
        selects("id = ? OR side = ?", Arrays.asList(1, 2), false, "UPDATE orders SET qty = ? WHERE id = ? OR side = ?");
        assertEquals("shop.orders AS o", new SqlText("UPDATE IGNORE shop.orders AS o SET o.qty = 1 WHERE o.id = 2")
            .selectUpdated().table);
    }

    @Test
    void dropsConditionsOnUpdatedColumns() {
        selects("id = ?", Collections.singletonList(2), true,
            "UPDATE orders SET qty = ?, version = ? WHERE id = ? AND version = ?");
        selects("o.id = ?", Collections.singletonList(2), true,
            "UPDATE orders o SET o.status = ? WHERE o.status = ? AND o.id = ?");
        rejects("UPDATE orders SET status = 'B' WHERE status = 'A'");
        rejects("UPDATE orders SET status = 'B' WHERE status = 'A' OR id = 1");
        rejects("UPDATE orders SET status = 'B' WHERE id = 1 AND qty = 2 OR status = 'A'");
    }

    @Test
    void rejectsStatementsItCannotReproduceSafely() {
        rejects("UPDATE orders SET qty = 1");
        rejects("UPDATE orders SET qty = 1 LIMIT 5");
        rejects("UPDATE orders SET qty = 1 WHERE side = 'BUY' ORDER BY id LIMIT 5");
        rejects("UPDATE orders o JOIN trades t ON o.id = t.id SET o.qty = 1 WHERE t.id = 2");
        rejects("UPDATE orders, trades SET qty = 1 WHERE id = 2");
        rejects("UPDATE orders SET qty = 1 WHERE id = (SELECT MAX(id) FROM trades)");
        rejects("UPDATE orders SET qty = 1 WHERE GET_LOCK('a', 10)");
        rejects("UPDATE orders SET qty = 1 WHERE id = @id");
        rejects("UPDATE orders SET qty = 1 WHERE id = 2; DELETE FROM orders");
        rejects("UPDATE orders SET qty = 1 WHERE id = 2 /* x */");
        rejects("UPDATE orders SET qty = 1 WHERE note = 'a\\' OR 1 = 1 -- '");
    }
}
