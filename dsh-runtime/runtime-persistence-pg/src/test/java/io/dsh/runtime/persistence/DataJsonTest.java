package io.dsh.runtime.persistence;

import static org.junit.jupiter.api.Assertions.*;

import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.util.*;
import org.junit.jupiter.api.Test;

class DataJsonTest {
    @Test void aListBoundByElementFailsWithTheSameElementAsBoundingTheWholeListEachTime() {
        var random = new Random(7);
        for (int round = 0; round < 20; round++) {
            var rows = new ArrayList<Map<String, Object>>();
            var size = new DataJson.ListBound();
            boolean whole, byElement;
            do {
                var row = row(random);
                rows.add(row);
                whole = tooLarge(() -> DataJson.bound(rows));
                byElement = tooLarge(() -> size.add(row));
                assertEquals(whole, byElement, "row " + rows.size() + " of round " + round);
            } while (!whole);
            assertTrue(rows.size() > 10, "several rows fit: " + rows.size());
        }
    }

    @Test void theLimitIs64KiBOfUtf8IncludingBracketsAndCommas() {
        // ["aaa"] is the text plus two quotes and two brackets.
        assertFalse(tooLarge(() -> new DataJson.ListBound().add("a".repeat(65532))));
        assertTrue(tooLarge(() -> new DataJson.ListBound().add("a".repeat(65533))));
        // Three bytes per character.
        assertFalse(tooLarge(() -> new DataJson.ListBound().add("好".repeat(21844))));
        assertTrue(tooLarge(() -> new DataJson.ListBound().add("好".repeat(21844) + "a")));
        // ["aaa","b"]: the second element adds a comma, two quotes and the text.
        for (int length : new int[] {65528, 65529}) {
            boolean past = length == 65529;
            var size = new DataJson.ListBound();
            size.add("a".repeat(length));
            assertEquals(past, tooLarge(() -> size.add("b")));
            assertEquals(past, tooLarge(() -> DataJson.bound(List.of("a".repeat(length), "b"))));
        }
    }

    @Test void boundedReturnsTheJsonItChecked() {
        var value = Map.of("ok", true, "value", List.of("好", 1));
        assertEquals(DataJson.write(value), DataJson.bounded(value));
        assertFalse(tooLarge(() -> DataJson.bounded("a".repeat(65534))));
        assertTrue(tooLarge(() -> DataJson.bounded("a".repeat(65535))));
    }

    /** A row like a session reads: strings in several scripts, numbers, a null and a JSON column. */
    private static Map<String, Object> row(Random random) {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", new UUID(random.nextLong(), random.nextLong()).toString());
        row.put("name", "订单 \"quoted\" \\ é 😀 \n".repeat(1 + random.nextInt(40)));
        row.put("quantity", random.nextLong());
        row.put("price", "12.34000000");
        row.put("active", random.nextBoolean());
        row.put("note", null);
        row.put("detail", Map.of("tags", List.of("a", "标签", random.nextInt()), "nested", Map.of("x", random.nextDouble())));
        row.put("text", "x".repeat(random.nextInt(2000)));
        return row;
    }
    private static boolean tooLarge(Runnable work) {
        try { work.run(); return false; }
        catch (PlatformException error) {
            assertEquals(ErrorCode.RESOURCE_LIMIT, error.code());
            assertEquals("result_size", error.details().get("rule"));
            return true;
        }
    }
}
