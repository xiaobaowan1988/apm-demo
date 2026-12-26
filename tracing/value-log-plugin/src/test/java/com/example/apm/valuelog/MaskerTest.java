package com.example.apm.valuelog;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MaskerTest {
    private final Masker masker = new Masker("password,passwd, secret,token");

    private void check(String expected, String text) {
        assertEquals(expected, masker.text(text));
    }

    @Test
    void masksOnlySensitiveFieldsInText() {
        check("{\"name\": \"bob\", \"userPassword\": ***, \"age\": 3}",
            "{\"name\": \"bob\", \"userPassword\": \"a\\\"b, c\", \"age\": 3}");
        check("{\"token\":***,\"id\":1}", "{\"token\":{\"v\":\"}\",\"x\":[1]},\"id\":1}");
        check("{\"tokens\": ***, \"id\": 1}", "{\"tokens\": [\"a\", \"b\"], \"id\": 1}");
        check("User{name=bob, PASSWORD=***}", "User{name=bob, PASSWORD=x y}");
        check("name=bob&access_token=***&id=1", "name=bob&access_token=abc&id=1");
        check("<user><password>***</password><id>1</id></user>", "<user><password>x</password><id>1</id></user>");
        // JSON 里嵌着 JSON 字符串
        check("{\"body\":\"{\\\"token\\\":***,\\\"id\\\":1}\"}", "{\"body\":\"{\\\"token\\\":\\\"abc\\\",\\\"id\\\":1}\"}");
    }

    @Test
    void keepsTextThatOnlyMentionsSensitiveWords() {
        check("please reset your password", "please reset your password");
        check("{\"note\": \"token expired\", \"id\": 1}", "{\"note\": \"token expired\", \"id\": 1}");
    }

    @Test
    void handlesTruncatedValues() {
        check("{\"password\": ***", "{\"password\": \"abc");
        check("{\"password\": ***", "{\"password\": {\"a\": \"b");
        check("password=", "password=");
    }

    @Test
    void masksErrorsThatMayContainValues() {
        assertEquals("ERROR java.lang.IllegalStateException: ***",
            masker.error(new IllegalStateException("Duplicate entry 'abc' for key 'users.token'")));
        assertEquals("ERROR java.lang.IllegalStateException: timeout", masker.error(new IllegalStateException("timeout")));
    }

    @Test
    void isDisabledByDefault() {
        assertEquals("password=x", Masker.INSTANCE.text("password=x"));
        Masker disabled = new Masker("none");
        assertEquals("password=x", disabled.text("password=x"));
        assertEquals("UPDATE t SET password = 'x'", new SqlText("UPDATE t SET password = 'x'").mask(disabled));
        assertFalse(disabled.isSensitive("password"));
    }
}
