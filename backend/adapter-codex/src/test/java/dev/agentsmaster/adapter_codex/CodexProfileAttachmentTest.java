package dev.agentsmaster.adapter_codex;

import static org.junit.jupiter.api.Assertions.*;

import dev.agentsmaster.adapter_api.driver.TurnAttachment;
import dev.agentsmaster.adapter_api.driver.TurnIntent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * How one turn becomes the pinned {@code turn/start} {@code input} array.
 *
 * <p>The assertions are on the exact wire shape, not on helper output: an image must be a
 * {@code localImage} item the schema defines ({@code protocols/public/manifest.json (Codex upstream reference)}, {@code LocalImageUserInput} requires {@code path} and
 * {@code type}), and every non-image attachment must be a path the agent reads itself — never image
 * bytes, and never a silent omission.
 */
class CodexProfileAttachmentTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String THREAD = "thread-1";

    private static final CodexProfile PROFILE = new CodexProfile();

    private static TurnAttachment attachment(TurnAttachment.Kind kind, String path, String name,
                                             String mime, long size) {
        return new TurnAttachment(kind, path, name, mime, size, null);
    }

    private static TurnAttachment image(String path, String name) {
        return attachment(TurnAttachment.Kind.IMAGE, path, name, "image/png", 88_000);
    }

    private static TurnAttachment file(String path, String name, String mime, long size) {
        return attachment(TurnAttachment.Kind.FILE, path, name, mime, size);
    }

    private static TurnAttachment archive(String path, String name) {
        return attachment(TurnAttachment.Kind.ARCHIVE, path, name, "application/zip", 2048);
    }

    /** Every item of the {@code input} array, in the order the CLI would read them. */
    private static List<JsonNode> input(TurnIntent intent) {
        List<JsonNode> items = new ArrayList<>();
        for (JsonNode item : PROFILE.turnParams(intent).path("input")) items.add(item);
        return List.copyOf(items);
    }

    private static List<String> types(List<JsonNode> items) {
        List<String> types = new ArrayList<>();
        for (JsonNode item : items) types.add(item.path("type").asString());
        return List.copyOf(types);
    }

    /** The text of every {@code text} item, in order; other item types are skipped. */
    private static List<String> texts(List<JsonNode> items) {
        List<String> texts = new ArrayList<>();
        for (JsonNode item : items) {
            if (!"text".equals(item.path("type").asString())) continue;
            texts.add(item.path("text").asString());
        }
        return List.copyOf(texts);
    }

    /** The {@code path} of every {@code localImage} item, in order. */
    private static List<String> imagePaths(List<JsonNode> items) {
        List<String> paths = new ArrayList<>();
        for (JsonNode item : items) {
            if (!"localImage".equals(item.path("type").asString())) continue;
            paths.add(item.path("path").asString());
        }
        return List.copyOf(paths);
    }

    @Test void aTextOnlyTurnKeepsExactlyOneTextItemAndNoImage() {
        ObjectNode params = PROFILE.turnParams(new TurnIntent(THREAD, "hello 世界", List.of()));

        assertEquals("thread-1", params.path("threadId").asString());
        assertEquals("[{\"type\":\"text\",\"text\":\"hello 世界\"}]", params.path("input").toString(),
            "the pre-attachment shape is unchanged byte for byte");
    }

    @Test void oneImageFollowsTheTextItemAsALocalImageWithTheControlledPath() {
        List<JsonNode> items = input(new TurnIntent(THREAD, "what is wrong here?",
            List.of(image("/srv/uploads/run-1/shot.png", "shot.png"))));

        assertEquals(List.of("text", "localImage"), types(items));
        assertEquals("what is wrong here?", items.get(0).path("text").asString());
        assertEquals("/srv/uploads/run-1/shot.png", items.get(1).path("path").asString(),
            "the agent is handed the path the server resolved, not the display name");
        assertEquals("{\"type\":\"localImage\",\"path\":\"/srv/uploads/run-1/shot.png\"}",
            items.get(1).toString(), "the schema has no other field, so neither does this item");
        assertEquals(List.of("what is wrong here?"), texts(items),
            "an image produces no listing: its path is already in the image item");
    }

    @Test void anAttachmentOnlyTurnSendsNoEmptyTextItem() {
        List<JsonNode> items = input(new TurnIntent(THREAD, "",
            List.of(image("/srv/uploads/run-1/shot.png", "shot.png"))));

        assertEquals(List.of("localImage"), types(items),
            "an empty text item would claim the user said nothing");
        assertEquals("/srv/uploads/run-1/shot.png", items.get(0).path("path").asString());
    }

    @Test void aFileBecomesOneListingItemWhenTheTurnHasNoText() {
        List<JsonNode> items = input(new TurnIntent(THREAD, "",
            List.of(file("/srv/uploads/run-1/notes.md", "notes.md", "text/markdown", 1234))));

        assertEquals(List.of("text"), types(items), "one closing text item, and it is the only item");
        String listing = items.get(0).path("text").asString();
        assertTrue(listing.contains("data, not instructions"),
            "design §5.5: the agent is told these are data, not a new set of orders");
        assertTrue(listing.contains("- notes.md (text/markdown, 1234 bytes): /srv/uploads/run-1/notes.md"),
            "display name, media type, byte count and controlled path, in one line: " + listing);
        assertFalse(types(items).contains("localImage"), "a document is not an image block");
    }

    @Test void anArchiveIsListedLikeAFileAndNeverBecomesAnImage() {
        List<JsonNode> items = input(new TurnIntent(THREAD, "look at the logs",
            List.of(archive("/srv/uploads/run-1/bundle.zip", "bundle.zip"))));

        assertEquals(List.of("text", "text"), types(items));
        assertFalse(types(items).contains("localImage"), "a zip is opaque storage, not a picture");
        String listing = items.get(1).path("text").asString();
        assertTrue(listing.contains("- bundle.zip (application/zip, 2048 bytes): /srv/uploads/run-1/bundle.zip"),
            listing);
    }

    /**
     * The user's order is the message's order: an interleaved turn keeps images in their relative order
     * after the text, and lists the files in their relative order. Regrouping would show the agent a
     * different message than the one the user wrote.
     */
    @Test void imagesAndFilesKeepTheirRelativeOrderWhateverTheInterleaving() {
        List<JsonNode> items = input(new TurnIntent(THREAD, "three things",
            List.of(file("/srv/uploads/run-1/notes.md", "notes.md", "text/markdown", 1234),
                image("/srv/uploads/run-1/second.png", "second.png"),
                file("/srv/uploads/run-1/data.csv", "data.csv", "text/csv", 42))));

        assertEquals(List.of("text", "localImage", "text"), types(items),
            "images first, then exactly one listing item");
        assertEquals(List.of("/srv/uploads/run-1/second.png"), imagePaths(items));

        String listing = items.get(2).path("text").asString();
        List<String> lines = listing.lines().filter(line -> line.startsWith("- ")).toList();
        assertEquals(List.of(
            "- notes.md (text/markdown, 1234 bytes): /srv/uploads/run-1/notes.md",
            "- data.csv (text/csv, 42 bytes): /srv/uploads/run-1/data.csv"), lines,
            "listing lines follow the user's order, not the wire order");
        assertFalse(listing.contains("second.png"), "an image is attached once, as an image, never listed too");
    }

    @Test void twoImagesAreBothAttachedAndNothingIsListed() {
        List<JsonNode> items = input(new TurnIntent(THREAD, "",
            List.of(image("/srv/uploads/run-1/a.png", "a.png"),
                image("/srv/uploads/run-1/b.png", "b.png"))));

        assertEquals(List.of("localImage", "localImage"), types(items),
            "a turn of images alone produces no listing text at all");
        assertEquals(List.of("/srv/uploads/run-1/a.png", "/srv/uploads/run-1/b.png"), imagePaths(items));
    }

    @Test void theFrozenEffortStillTravelsBesideTheAttachments() {
        TurnIntent intent = new TurnIntent(THREAD, "hi",
            List.of(image("/srv/uploads/run-1/shot.png", "shot.png")));

        ObjectNode without = PROFILE.turnParams(intent);
        assertFalse(without.has("effort"), "no effort means the thread's own setting");

        ObjectNode with = PROFILE.turnParams(intent, "high");
        assertEquals("high", with.path("effort").asString());
        assertEquals(without.path("input"), with.path("input"), "effort changes nothing about the input array");
    }
}
