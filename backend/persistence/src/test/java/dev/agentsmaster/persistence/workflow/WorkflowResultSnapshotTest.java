package dev.agentsmaster.persistence.workflow;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowResultSnapshotTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void managedManifestUsesTheSingleFinalItemWithLatePhaseMetadata() {
        var selection = managedTurn("Progress.{}");
        selection.accept("run.text.delta", JSON.readTree("""
            {"manifestTurnId":"turn","messageId":"progress","phase":"commentary","text":"Progress."}
            """));
        selection.accept("run.text.delta", JSON.readTree("""
            {"manifestTurnId":"turn","messageId":"final","text":"{}"}
            """));
        selection.accept("run.text.delta", JSON.readTree("""
            {"manifestTurnId":"turn","messageId":"final","phase":"final_answer","mode":"metadata","text":""}
            """));
        complete(selection);
        assertArrayEquals("{}".getBytes(StandardCharsets.UTF_8), selection.bytes());
    }

    @Test void managedManifestRejectsAnItemFromAnotherTurn() {
        var selection = managedTurn("{}");
        selection.accept("run.text.delta", JSON.readTree("""
            {"manifestTurnId":"other","messageId":"final","phase":"final_answer","text":"{}"}
            """));
        complete(selection);
        assertThrows(IllegalArgumentException.class, selection::bytes);
    }

    @Test void historicalOutputKeepsTheOriginalFullBody() {
        var selection = new ManagedFinalItem(null, "Progress.{}");
        selection.accept("run.turn.started", JSON.readTree("""
            {"nativeTurnId":"turn"}
            """));
        complete(selection);
        assertArrayEquals("Progress.{}".getBytes(StandardCharsets.UTF_8), selection.bytes());
    }

    private static ManagedFinalItem managedTurn(String body) {
        var selection = new ManagedFinalItem("turn", body);
        selection.accept("run.turn.started", JSON.readTree("""
            {"nativeTurnId":"turn","manifestTurnId":"turn"}
            """));
        return selection;
    }

    private static void complete(ManagedFinalItem selection) {
        selection.accept("run.turn.completed", JSON.readTree("""
            {"nativeTurnId":"turn"}
            """));
    }

    @Test void classifiedManifestAndFileFailuresRemainSeparateFromNativeSuccess(@TempDir Path workspace) throws Exception {
        Path root=workspace.toRealPath();
        var json=JsonMapper.builder().build();
        var manifest=json.createObjectNode().put("schemaVersion",1).put("complete",true)
            .put("acceptedAssignmentDigest","assignment");
        var result=manifest.putObject("result");
        result.putObject("validation");
        var items=result.putArray("artifacts");
        byte[] bytes={1,2,3,4};
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var first=items.addObject().put("path","first.csv").put("size",bytes.length).put("sha256",sha);
        assertEquals("ARTIFACT_FILE_MISSING",assertThrows(IllegalArgumentException.class,
            ()->WorkflowResultSnapshot.validateArtifacts(manifest,"assignment",root,4)).getMessage());
        Files.write(root.resolve("first.csv"),bytes);
        manifest.put("complete",false);
        assertEquals("MANIFEST_INCOMPLETE",assertThrows(IllegalArgumentException.class,
            ()->WorkflowResultSnapshot.validateArtifacts(manifest,"assignment",root,4)).getMessage());
        manifest.put("complete",true);
        assertEquals(items,WorkflowResultSnapshot.validateArtifacts(manifest,"assignment",root,4));
        Files.write(root.resolve("second.csv"),bytes);
        items.add(first.deepCopy().put("path","second.csv"));
        assertEquals("ARTIFACT_BUDGET_EXCEEDED",assertThrows(IllegalArgumentException.class,
            ()->WorkflowResultSnapshot.validateArtifacts(manifest,"assignment",root,7)).getMessage());
        assertEquals(items,WorkflowResultSnapshot.validateArtifacts(manifest,"assignment",root,8));
        first.put("sha256","0".repeat(64));
        assertEquals("MANIFEST_ARTIFACT_MISMATCH",assertThrows(IllegalArgumentException.class,
            ()->WorkflowResultSnapshot.validateArtifacts(manifest,"assignment",root,8)).getMessage());
        first.put("path","../absent.csv");
        assertEquals("ARTIFACT_PATH",assertThrows(IllegalArgumentException.class,
            ()->WorkflowResultSnapshot.validateArtifacts(manifest,"assignment",root,8)).getMessage());
    }
}
