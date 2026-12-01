package dev.agentsmaster.adapter_api.driver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The turn shape every adapter now receives (production issue 3, T4).
 *
 * <p>These are contract facts, not adapter behaviour: "text or a file" is what makes an attachment-only
 * message legal, and the immutable ordered list is what keeps the native render in the user's order.
 */
class TurnIntentTest {

    private static TurnAttachment image(String path) {
        return new TurnAttachment(TurnAttachment.Kind.IMAGE, path, "shot.png", "image/png", 1024, "a".repeat(64));
    }

    private static TurnAttachment file(String path) {
        return new TurnAttachment(TurnAttachment.Kind.FILE, path, "notes.md", "text/markdown", 12, null);
    }

    @Test
    void textOnlyTurnKeepsItsOldMeaning() {
        var intent = new TurnIntent("thread-1", "hello");
        assertEquals("hello", intent.text());
        assertTrue(intent.attachments().isEmpty());
        assertFalse(intent.hasNativeImages());
    }

    @Test
    void attachmentOnlyTurnIsLegal() {
        var intent = new TurnIntent("thread-1", "", List.of(image("/srv/a/shot.png")));
        assertEquals("", intent.text());
        assertTrue(intent.hasAttachments());
        assertTrue(intent.hasNativeImages());
    }

    @Test
    void neitherTextNorFileIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new TurnIntent("thread-1", "   "));
        assertThrows(IllegalArgumentException.class, () -> new TurnIntent("thread-1", null, List.of()));
    }

    @Test
    void nullTextWithAttachmentsIsAnEmptyMessageBody() {
        var intent = new TurnIntent("thread-1", null, List.of(file("/srv/a/notes.md")));
        assertEquals("", intent.text());
        assertFalse(intent.hasNativeImages());
    }

    @Test
    void attachmentsAreOrderedAndImmutable() {
        var source = new ArrayList<>(List.of(file("/srv/a/notes.md"), image("/srv/a/shot.png")));
        var intent = new TurnIntent("thread-1", "look", source);
        source.clear();
        assertEquals(2, intent.attachments().size());
        assertEquals("notes.md", intent.attachments().getFirst().fileName());
        assertEquals("shot.png", intent.attachments().get(1).fileName());
        assertThrows(UnsupportedOperationException.class,
            () -> intent.attachments().add(file("/srv/a/other.md")));
    }

    @Test
    void aSessionIsStillRequired() {
        assertThrows(IllegalArgumentException.class, () -> new TurnIntent(" ", "hello"));
        assertThrows(IllegalArgumentException.class, () -> new TurnIntent(null, "hello"));
    }

    @Test
    void attachmentFieldsAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> new TurnAttachment(null, "/p", "n", "m", 1, null));
        assertThrows(IllegalArgumentException.class,
            () -> new TurnAttachment(TurnAttachment.Kind.FILE, " ", "n", "m", 1, null));
        assertThrows(IllegalArgumentException.class,
            () -> new TurnAttachment(TurnAttachment.Kind.FILE, "/p", " ", "m", 1, null));
        assertThrows(IllegalArgumentException.class,
            () -> new TurnAttachment(TurnAttachment.Kind.FILE, "/p", "n", " ", 1, null));
        assertThrows(IllegalArgumentException.class,
            () -> new TurnAttachment(TurnAttachment.Kind.FILE, "/p", "n", "m", -1, null));
        assertThrows(IllegalArgumentException.class,
            () -> new TurnAttachment(TurnAttachment.Kind.FILE, "/p", "n", "m", 1, "short"));
    }

    @Test
    void kindTokensResolveExactly() {
        assertEquals(TurnAttachment.Kind.IMAGE, TurnAttachment.Kind.fromWire("image").orElseThrow());
        assertEquals(TurnAttachment.Kind.ARCHIVE, TurnAttachment.Kind.fromWire("archive").orElseThrow());
        assertTrue(TurnAttachment.Kind.fromWire("executable").isEmpty());
        assertTrue(TurnAttachment.Kind.fromWire(null).isEmpty());
    }
}
