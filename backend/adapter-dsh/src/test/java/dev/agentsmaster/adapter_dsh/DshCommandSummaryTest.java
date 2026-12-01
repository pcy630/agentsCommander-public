package dev.agentsmaster.adapter_dsh;

import static org.junit.jupiter.api.Assertions.*;
import dev.agentsmaster.adapter_api.AgentSignal;
import dev.agentsmaster.adapter_api.AgentSignalType;
import dev.agentsmaster.adapter_api.driver.*;
import dev.agentsmaster.runtime.RuntimeIo;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Synthetic frames through the real driver: no CLI, shell, model or private workspace. */
@Timeout(15)
class DshCommandSummaryTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION = "synthetic-session", MARK = "SYNTHETIC_PRIVATE_M5";
    private static final String COMPLEX = "复杂或未识别命令（内容已隐藏）";
    private static final String GIT = "命令：git status", PWSH = "命令：Get-ChildItem";
    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(3, TimeUnit.SECONDS);
    }
    private static final class Hold extends InputStream {
        final CountDownLatch done = new CountDownLatch(1);
        @Override public int read() { try { done.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } return -1; }
        @Override public void close() { done.countDown(); }
    }
    private static final class Lines extends ByteArrayOutputStream {
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        @Override public synchronized void flush() { lines.add(toString(StandardCharsets.UTF_8)); reset(); }
    }
    private static final class Harness implements AutoCloseable {
        final Hold in = new Hold(); final Lines out = new Lines();
        final List<DriverSignal> signals = new CopyOnWriteArrayList<>(); final DshDriver driver;
        Harness() { driver = new DshDriver(new RuntimeIo() {
            public InputStream stdout() { return in; } public InputStream stderr() { return InputStream.nullInputStream(); }
            public OutputStream stdin() { return out; }
        }, signals::add); }
        JsonNode sent() throws Exception { String line = out.lines.poll(3, TimeUnit.SECONDS); assertNotNull(line, "missing outbound frame"); return JSON.readTree(line); }
        void feed(JsonNode frame) { driver.receive(JSON.writeValueAsString(frame)); }
        void open() throws Exception {
            var stage = driver.openSession(SessionRequest.fresh("/synthetic")); JsonNode req = sent();
            ObjectNode response = JSON.createObjectNode().put("jsonrpc", "2.0"); response.set("id", req.get("id").deepCopy());
            response.putObject("result").put("sessionId", SESSION); feed(response); assertEquals(SESSION, await(stage).nativeSessionId());
        }
        JsonNode prompt() throws Exception { assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.submit(new TurnIntent(SESSION, "synthetic"))).kind()); JsonNode p = sent(); assertEquals("session/prompt", p.path("method").asString()); return p; }
        void terminal(JsonNode prompt) { ObjectNode r = JSON.createObjectNode().put("jsonrpc", "2.0"); r.set("id", prompt.get("id").deepCopy()); r.putObject("result").put("stopReason", "end_turn"); feed(r); }
        void update(String session, String call, String title, JsonNode input, boolean statusOnly) {
            ObjectNode frame = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "session/update");
            ObjectNode params = frame.putObject("params").put("sessionId", session); ObjectNode update = params.putObject("update");
            update.put("sessionUpdate", statusOnly ? "tool_call_update" : "tool_call").put("toolCallId", call).put("status", "in_progress");
            if (title != null) update.put("title", title); if (input != null) update.set("rawInput", input); feed(frame);
        }
        AgentSignal card(String call, int id) {
            long before = signals.stream().filter(s -> s instanceof DriverSignal.Signal x && x.signal().type() == AgentSignalType.DECISION_REQUEST).count();
            ObjectNode frame = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", "session/request_permission");
            ObjectNode params = frame.putObject("params").put("sessionId", SESSION); params.putObject("toolCall").put("toolCallId", call);
            params.putArray("options").addObject().put("optionId", "allow-once").put("name", "Allow").put("kind", "allow_once"); feed(frame);
            List<AgentSignal> cards = signals.stream().filter(s -> s instanceof DriverSignal.Signal x && x.signal().type() == AgentSignalType.DECISION_REQUEST).map(s -> ((DriverSignal.Signal)s).signal()).toList();
            assertEquals(before + 1, cards.size(), "permission must be published for the active prompt"); return cards.getLast();
        }
        String publicPayloads() { StringBuilder b = new StringBuilder(); for (DriverSignal s : signals) if (s instanceof DriverSignal.Signal x) b.append(JSON.writeValueAsString(x.signal().payload())); return b.toString(); }
        void noSecrets() { assertFalse(publicPayloads().contains(MARK), "synthetic private marker reached an AgentSignal.payload"); }
        void answer(AgentSignal card) throws Exception {
            JsonNode ref = card.payload().path("nativeRef"); assertTrue(ref.isObject()); assertTrue(ref.path("rpcId").isIntegralNumber()); assertEquals(0, ref.path("rpcId").asInt());
            assertEquals(DeliveryEvidence.Kind.WRITTEN, await(driver.answer(ref, JSON.createObjectNode().put("optionId", "allow-once"))).kind());
            JsonNode wire = sent(); assertTrue(wire.path("id").isIntegralNumber()); assertEquals(0, wire.path("id").asInt());
            assertEquals("allow-once", wire.path("result").path("outcome").path("optionId").asString());
        }
        @Override public void close() { try { driver.close(); } finally { in.close(); } }
    }
    private static ObjectNode input(String command, String workdir) {
        ObjectNode node = JSON.createObjectNode(); if (command != null) node.put("command", command); if (workdir != null) node.put("workdir", workdir);
        node.put("description", MARK + "_description").put("body", MARK + "_body").put("content", MARK + "_content"); node.putObject("env").put("secret", MARK + "_env"); return node;
    }
    private static String question(Harness h, String call) { return h.card(call, 0).payload().path("question").asString(); }
    private static void expectCategory(String expected, String actual) { assertTrue(actual.contains(expected), "expected " + expected + "; published question=" + actual); }
    private static void oneComplex(String title, String command) throws Exception {
        try (var h = new Harness()) { h.open(); h.prompt(); h.update(SESSION, "c", title, input(command, "  ../work dir  "), false);
            String q = question(h, "c"); h.noSecrets(); assertAll(() -> expectCategory(COMPLEX,q), () -> assertFalse(q.contains(GIT),q), () -> assertFalse(q.contains(PWSH),q), () -> assertTrue(q.contains("  ../work dir  "),q)); }
    }
    @Test void compoundAndUnknownWholeStringsAreHidden() {
        List<org.junit.jupiter.api.function.Executable> cases = List.of(
            () -> oneComplex("bash", "git status; " + MARK), () -> oneComplex("bash", "git status $(" + MARK + ")"),
            () -> oneComplex("pwsh", "Get-ChildItem | " + MARK), () -> oneComplex("bash", MARK + "_program --x"),
            () -> oneComplex("bash", "git status\n" + MARK), () -> oneComplex("bash", "git status && " + MARK),
            () -> oneComplex("bash", "git status " + "x".repeat(4100) + "; " + MARK));
        assertAll(cases);
    }
    @Test void simpleCategoryHidesAllPayloadsAndAnswerRetainsNumericZero() throws Exception {
        try (var h = new Harness()) { h.open(); h.prompt(); h.update(SESSION,"c","bash",input("git status -- " + MARK,"  ../work dir  "),false);
            AgentSignal card = h.card("c",0); String q = card.payload().path("question").asString(); expectCategory(GIT,q); assertTrue(q.contains("参数已隐藏")); assertTrue(q.contains("  ../work dir  ")); h.answer(card); h.noSecrets(); }
    }
    @Test void newComplexCommandReplacesEarlierSimpleEvenWithoutTitle() throws Exception {
        try (var h = new Harness()) { h.open(); h.prompt(); h.update(SESSION,"c","bash",input("git status",null),false);
            h.update(SESSION,"c",null,input("git status; " + MARK,null),true); h.update(SESSION,"c",null,null,true);
            String q=question(h,"c"); h.noSecrets(); expectCategory(COMPLEX,q); assertFalse(q.contains(GIT),q); }
    }
    private static void presentInvalidCommand(JsonNode command) throws Exception {
        try (var h = new Harness()) { h.open(); h.prompt(); h.update(SESSION,"c","bash",input("git status",null),false);
            ObjectNode replacement=JSON.createObjectNode(); replacement.set("command",command); h.update(SESSION,"c",null,replacement,true);
            String q=question(h,"c");h.noSecrets(); assertFalse(q.contains(GIT),"present invalid command reused old category; published question="+q); }
    }
    @Test void objectCommandRevokesEarlierSimpleCategory() throws Exception { presentInvalidCommand(JSON.createObjectNode().put("value",MARK)); }
    @Test void blankCommandRevokesEarlierSimpleCategory() throws Exception { presentInvalidCommand(JSON.getNodeFactory().stringNode("   ")); }
    @Test void nullCommandRevokesEarlierSimpleCategory() throws Exception { presentInvalidCommand(JSON.getNodeFactory().nullNode()); }
    @Test void numericCommandRevokesEarlierSimpleCategory() throws Exception { presentInvalidCommand(JSON.getNodeFactory().numberNode(42)); }
    @Test void absentCommandStatusPreservesSimpleCategory() throws Exception {
        try(var h=new Harness()){h.open();h.prompt();h.update(SESSION,"c","bash",input("git status",null),false);h.update(SESSION,"c",null,null,true);
            String q=question(h,"c");h.noSecrets();expectCategory(GIT,q);assertTrue(q.contains("工作目录未观察"),q);}
    }
    @Test void splitTitleBeforeCommandRecognizesObservedCategory() throws Exception {
        try(var h=new Harness()){h.open();h.prompt();h.update(SESSION,"c","bash",null,false);h.update(SESSION,"c",null,input("git status", "  ../split  "),true);
            String q=question(h,"c");h.noSecrets();assertTrue(q.contains("  ../split  "),q);expectCategory(GIT,q);}
    }
    @Test void splitCommandBeforeTitleRecognizesObservedCategory() throws Exception {
        try(var h=new Harness()){h.open();h.prompt();h.update(SESSION,"c",null,input("git status", "../split"),false);h.update(SESSION,"c","bash",null,true);
            String q=question(h,"c");h.noSecrets();assertTrue(q.contains("../split"),q);expectCategory(GIT,q);}
    }
    @Test void workdirSeparateAndStatusOnlyKeepsObservedValue() throws Exception {
        try(var h=new Harness()){h.open();h.prompt();h.update(SESSION,"c","bash",input("git status",null),false);h.update(SESSION,"c",null,input(null,"  ../work\ndir  "),true);h.update(SESSION,"c",null,null,true);
            String q=question(h,"c");h.noSecrets();expectCategory(GIT,q);assertTrue(q.contains("  ../workdir  "),q);}
    }
    @Test void interleavedCallsAndForeignSessionCannotReplaceOneAnother() throws Exception {
        try(var h=new Harness()){h.open();h.prompt();h.update(SESSION,"a","bash",input("git status","../a"),false);h.update(SESSION,"b","pwsh",input("Get-ChildItem","../b"),false);
            h.update("foreign-session","a","pwsh",input("Get-ChildItem","../foreign"),false);String a=question(h,"a"), b=h.card("b",1).payload().path("question").asString();h.noSecrets();
            expectCategory(GIT,a);assertTrue(a.contains("../a"),a);assertFalse(a.contains("../foreign"),a);expectCategory(PWSH,b);assertTrue(b.contains("../b"),b);}
    }
    @Test void terminalThenNewPromptCannotInheritSameCallSummary() throws Exception {
        try(var h=new Harness()){h.open();JsonNode first=h.prompt();h.update(SESSION,"c","bash",input("git status","../old"),false);h.terminal(first);h.prompt();h.update(SESSION,"c",null,null,true);
            String q=question(h,"c");h.noSecrets();assertFalse(q.contains(GIT),q);assertFalse(q.contains("../old"),q);assertTrue(q.contains("工作目录未观察"),q);}
    }
    @Test void workdirIsOnlyTakenFromItsOwnFieldAndBoundedWithoutNormalizing() throws Exception {
        try(var h=new Harness()){h.open();h.prompt();String longPath="  ../"+"x".repeat(520);h.update(SESSION,"c","bash",input("git status",longPath),false);
            String q=question(h,"c");h.noSecrets();expectCategory(GIT,q);assertTrue(q.contains(longPath.substring(0,512)+"\u2026\uff08\u5df2\u622a\u65ad\uff09"),q);assertFalse(q.contains(longPath),q);}
        try(var h=new Harness()){h.open();h.prompt();ObjectNode raw=input("git status",null);raw.put("cwd",MARK+"_cwd");raw.put("workingDirectory",MARK+"_working_directory");
            h.update(SESSION,"c","bash",raw,false);String q=question(h,"c");h.noSecrets();expectCategory(GIT,q);assertTrue(q.contains("\u5de5\u4f5c\u76ee\u5f55\u672a\u89c2\u5bdf"),q);}
    }
    @Test void retainedSummaryContainsOnlyBoundedScalarValues() throws Exception {
        try(var h=new Harness()){h.open();h.prompt();h.update(SESSION,"c","bash",input("git status -- " + MARK,"../work"),false);question(h,"c");h.noSecrets();
            Field field=DshDriver.class.getDeclaredField("toolSummaries");field.setAccessible(true);Object value=((Map<?,?>)field.get(h.driver)).get("c");assertNotNull(value);
            assertTrue(value.getClass().isRecord());for(RecordComponent part:value.getClass().getRecordComponents()){assertTrue(part.getType()==String.class || part.getType()==long.class,part.getName());part.getAccessor().setAccessible(true);Object partValue=part.getAccessor().invoke(value);assertFalse(String.valueOf(partValue).contains(MARK),part.getName());}}
    }
    @Test void aCandidateIsHiddenUntilItsObservedToolTitleMatches() throws Exception {
        try (var h = new Harness()) {
            h.open(); h.prompt();
            h.update(SESSION, "c", null, input("git status -- " + MARK, "../split"), false);
            String beforeTitle = h.card("c", 0).payload().path("question").asString();
            h.update(SESSION, "c", "unknown-tool", null, true);
            String unknownTitle = h.card("c", 1).payload().path("question").asString();
            h.update(SESSION, "c", "bash", null, true);
            String matchingTitle = h.card("c", 2).payload().path("question").asString();
            h.noSecrets();
            assertAll(() -> expectCategory(COMPLEX, beforeTitle),
                () -> assertFalse(beforeTitle.contains(GIT), beforeTitle),
                () -> expectCategory(COMPLEX, unknownTitle),
                () -> assertFalse(unknownTitle.contains(GIT), unknownTitle),
                () -> expectCategory(GIT, matchingTitle));
        }
    }

    @Test void aChangedToolTitleCannotReuseAnotherToolsCategory() throws Exception {
        try (var h = new Harness()) {
            h.open(); h.prompt();
            h.update(SESSION, "c", "bash", input("git status", null), false);
            h.update(SESSION, "c", "pwsh", null, true);
            String wrongFamily = h.card("c", 0).payload().path("question").asString();
            h.update(SESSION, "c", "unknown-tool", null, true);
            String unknown = h.card("c", 1).payload().path("question").asString();
            h.noSecrets();
            assertAll(() -> expectCategory(COMPLEX, wrongFamily),
                () -> assertFalse(wrongFamily.contains(GIT), wrongFamily),
                () -> expectCategory(COMPLEX, unknown),
                () -> assertFalse(unknown.contains(GIT), unknown));
        }
    }

}
