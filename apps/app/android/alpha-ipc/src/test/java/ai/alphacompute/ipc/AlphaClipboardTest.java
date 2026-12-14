// spec/app/assistant/chats.md, "Story: Reuse words from a message"
package ai.alphacompute.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class AlphaClipboardTest {
    @Test public void blankLockedAndRejectedCopiesKeepThePreviousWordsAndAllowRetry() {
        var writes = new ArrayList<String>();
        assertFalse(AlphaClipboard.write("  \n", true, writes::add));
        assertFalse(AlphaClipboard.write("hidden", false, writes::add));
        assertFalse(AlphaClipboard.write("try", true, value -> { throw new SecurityException(); }));
        assertTrue(writes.isEmpty());
        String words = "  First line\nSecond line  ";
        assertTrue(AlphaClipboard.write(words, true, writes::add));
        assertEquals(List.of(words), writes);
    }
}
