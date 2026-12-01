package dev.agentsmaster.persistence.workflow;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowJcsTest {
    @Test void ecmascriptIeee754SamplesFromRfc8785() {
        String[][] samples={{"0000000000000000","0"},{"8000000000000000","0"},{"0000000000000001","5e-324"},
            {"8000000000000001","-5e-324"},{"7fefffffffffffff","1.7976931348623157e+308"},
            {"4340000000000000","9007199254740992"},{"4430000000000000","295147905179352830000"},
            {"44b52d02c7e14af5","9.999999999999997e+22"},{"44b52d02c7e14af6","1e+23"},
            {"44b52d02c7e14af7","1.0000000000000001e+23"},{"444b1ae4d6e2ef4e","999999999999999700000"},
            {"444b1ae4d6e2ef4f","999999999999999900000"},{"444b1ae4d6e2ef50","1e+21"},
            {"3eb0c6f7a0b5ed8c","9.999999999999997e-7"},{"3eb0c6f7a0b5ed8d","0.000001"},
            {"41b3de4355555553","333333333.3333332"},{"41b3de4355555554","333333333.33333325"},
            {"41b3de4355555555","333333333.3333333"},{"41b3de4355555556","333333333.3333334"},
            {"41b3de4355555557","333333333.33333343"},{"becbf647612f3696","-0.0000033333333333333333"}};
        for (var row:samples) assertEquals(row[1],WorkflowJcs.number(Double.longBitsToDouble(Long.parseUnsignedLong(row[0],16))),row[0]);
        assertThrows(IllegalArgumentException.class,() -> WorkflowJcs.number(Double.NaN));
        assertThrows(IllegalArgumentException.class,() -> WorkflowJcs.number(Double.POSITIVE_INFINITY));
    }
    @Test void deterministicV8NumberVectorsMatchJava() throws Exception {
        try (var input=getClass().getResourceAsStream("/workflow/jcs-ieee754.tsv")) {
            assertNotNull(input); String[] lines=new String(input.readAllBytes(),StandardCharsets.UTF_8).split("\\R");
            assertTrue(lines.length>4900);
            for (int i=1;i<lines.length;i++) {
                String[] pair=lines[i].split("\\t");
                assertEquals(pair[1],WorkflowJcs.number(Double.longBitsToDouble(Long.parseUnsignedLong(pair[0],16))),pair[0]);
            }
        }
    }
    @Test void sortsUtf16AndEscapesStringsRecursively() {
        String input="{\"z\":1,\"€\":{\"b\":\"\\n\",\"a\":\"\\u000f\"},\"a\":[true,null,\"雪\"]}";
        assertEquals("{\"a\":[true,null,\"雪\"],\"z\":1,\"€\":{\"a\":\"\\u000f\",\"b\":\"\\n\"}}",
            WorkflowJcs.canonical(WorkflowJcs.parse(input.getBytes(StandardCharsets.UTF_8))));
    }
    @Test void duplicateNamesAndUnpairedSurrogatesAreRejected() {
        assertThrows(RuntimeException.class,() -> WorkflowJcs.parse("{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(RuntimeException.class,() -> WorkflowJcs.parse("{\"a\":1} true".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class,() -> WorkflowJcs.canonical(WorkflowJcs.parse("{\"s\":\"\\ud800\"}".getBytes(StandardCharsets.UTF_8))));
    }
    @Test void commandDigestsMatchV8AndFrozenCreateReceipt() throws Exception {
        try (var input=getClass().getResourceAsStream("/workflow/command-vectors.tsv")) {
            assertNotNull(input);
            for (String line:new String(input.readAllBytes(),StandardCharsets.UTF_8).split("\\R")) {
                String[] columns=line.split("\\t",3);
                try (var raw=getClass().getResourceAsStream("/workflow/"+columns[0]+".json")) {
                    assertNotNull(raw); var node=WorkflowJcs.parse(raw.readAllBytes());
                    assertEquals(columns[2],WorkflowJcs.canonical(node));
                    assertEquals(columns[1],WorkflowJcs.digest(node));
                    if (columns[0].equals("create")) assertEquals("sha256:6fdc52a4fc3fd7122244e254d1e473c766ecbbf81b21f92fd79da5f7ab79d9c2",columns[1]);
                }
            }
        }
    }
}
