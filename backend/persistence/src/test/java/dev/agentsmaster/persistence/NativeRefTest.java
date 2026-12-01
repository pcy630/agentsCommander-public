package dev.agentsmaster.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one property that makes {@code decision.native_ref_hash} trustworthy: a native id keeps its JSON
 * type, so numeric {@code 0} and string {@code "0"} are two different questions, and object key order is
 * not part of the identity.
 *
 * <p>This is not pedantry. Both protocols in this workbench number their requests with plain integers,
 * and a hash that coerced everything to string would make request 0 and request "0" the same decision --
 * so the second answer would be delivered to the first question, or dropped as a duplicate.
 */
class NativeRefTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void aNumericZeroIsNotTheStringZero() {
        String numeric = NativeRef.hash(JSON.readTree("{\"id\":0}"));
        String textual = NativeRef.hash(JSON.readTree("{\"id\":\"0\"}"));
        assertNotEquals(numeric, textual);
        assertEquals("{\"id\":0}", NativeRef.canonical(JSON.readTree("{\"id\":0}")));
        assertEquals("{\"id\":\"0\"}", NativeRef.canonical(JSON.readTree("{\"id\":\"0\"}")));
    }

    @Test void keyOrderIsNotIdentityButArrayOrderIs() {
        assertEquals(
            NativeRef.hash(JSON.readTree("{\"method\":\"approval\",\"id\":7}")),
            NativeRef.hash(JSON.readTree("{\"id\":7,\"method\":\"approval\"}")));
        assertNotEquals(
            NativeRef.hash(JSON.readTree("{\"ids\":[1,2]}")),
            NativeRef.hash(JSON.readTree("{\"ids\":[2,1]}")));
    }

    @Test void nestingIsCanonicalisedAtEveryLevel() {
        assertEquals(
            "{\"a\":{\"b\":1,\"c\":[true,null]},\"z\":\"x\"}",
            NativeRef.canonical(JSON.readTree("{\"z\":\"x\",\"a\":{\"c\":[true,null],\"b\":1}}")));
    }

    @Test void theHashIsSixtyFourLowercaseHexCharacters() {
        String hash = NativeRef.hash(JSON.readTree("{\"id\":1}"));
        assertTrue(hash.matches("^[0-9a-f]{64}$"), hash);
        assertEquals(hash, NativeRef.hash(JSON.readTree("{\"id\":1}")), "the same reference must hash the same");
    }

    @Test void anAbsentReferenceIsRefusedInsteadOfHashed() {
        assertThrows(RepositoryException.class, () -> NativeRef.canonical(null));
        assertThrows(RepositoryException.class, () -> NativeRef.canonical(JSON.readTree("null")));
    }
}
