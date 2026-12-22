package example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.ocaml4j.examples.TextStats;

/** Java calling OCaml through the generated facade, as an ordinary Maven dependency. */
class TextStatsTest {
    static final String TEXT = "A man, a plan, a canal: Panama";

    @Test
    void callsOCaml() {
        assertEquals(7, TextStats.wordCount(TEXT));
        assertEquals("Panama", TextStats.longestWord(TEXT));
        assertEquals(3.0, TextStats.meanLength(TEXT), 1e-9); // 21 letters in 7 words
        assertTrue(TextStats.isPalindrome(TEXT));
        assertFalse(TextStats.isPalindrome("OCaml on the JVM"));
        assertEquals("", TextStats.longestWord(""));
    }

    @Test
    void fromManyThreads() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Long>> results = new java.util.ArrayList<>();
            for (int i = 0; i < 64; i++) {
                String text = "word ".repeat(i + 1);
                results.add(pool.submit(() -> TextStats.wordCount(text)));
            }
            for (int i = 0; i < 64; i++) assertEquals(i + 1, results.get(i).get());
        } finally {
            pool.shutdown();
        }
    }
}
