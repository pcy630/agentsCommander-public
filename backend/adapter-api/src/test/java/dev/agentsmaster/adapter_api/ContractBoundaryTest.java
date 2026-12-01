package dev.agentsmaster.adapter_api;

import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import dev.agentsmaster.domain.TaskState;
import static org.junit.jupiter.api.Assertions.*;
class ContractBoundaryTest {
    private static final UUID ID=UUID.fromString("00000000-0000-0000-0000-000000000001");
    @Test void submittedAttachmentsAreImmutableSnapshots() { var ids=new ArrayList<UUID>(); ids.add(ID); var request=new SubmitTaskRequest("hello",ids); ids.clear(); assertEquals(List.of(ID),request.attachmentIds()); assertThrows(UnsupportedOperationException.class,()->request.attachmentIds().clear()); }
    @Test void capabilitiesCannotChangeAfterProbe() { var entries=new EnumMap<Capability,Support>(Capability.class); entries.put(Capability.USAGE,Support.UNVERIFIED); var caps=new Capabilities(entries); entries.clear(); assertEquals(Support.UNVERIFIED,caps.entries().get(Capability.USAGE)); assertThrows(UnsupportedOperationException.class,()->caps.entries().clear()); }
    @Test void turnAttachmentListCannotBeMutatedByCaller() { var refs=new ArrayList<TextAttachment>(); refs.add(new TextAttachment(ID,"note.txt","0".repeat(64),"body")); var input=new TurnInput(ID,"native","hello",refs); refs.clear(); assertEquals(1,input.attachments().size()); }
    @Test void unknownNativeIdsRemainExplicitNulls() { var receipt=new TurnReceipt(null,null); var json=JsonMapper.builder().build().valueToTree(receipt); assertTrue(json.has("nativeTurnId")); assertTrue(json.get("nativeTurnId").isNull()); }
    @Test void anAdmissionReceiptNeverCarriesANativeTurnIdAndTheOriginsNeverMix() {
        var identity=new TurnIdentity("7",TurnIdentity.Origin.CLIENT_JSON_RPC);
        var written=TurnReceipt.written(identity);
        assertEquals("written",written.deliveryEvidence());
        assertNull(written.nativeTurnId());
        // A client-correlated turn has no native identity, so every fabricated combination is rejected.
        assertThrows(IllegalArgumentException.class,()->new TurnReceipt("turn-1",null,identity,TurnReceipt.EVIDENCE_WRITTEN));
        assertThrows(IllegalArgumentException.class,()->new TurnReceipt(null,null,identity,TurnReceipt.EVIDENCE_NATIVE_ACK));
        assertThrows(IllegalArgumentException.class,()->new TurnReceipt(null,null,new TurnIdentity("t",TurnIdentity.Origin.NATIVE_TURN),TurnReceipt.EVIDENCE_WRITTEN));
        assertThrows(IllegalArgumentException.class,()->TurnReceipt.written(null));
    }
    @Test void aTurnCompletionIsBoundedAndNeverCarriesANativeCauseWhenSuccessful() {
        var identity=new TurnIdentity("7",TurnIdentity.Origin.CLIENT_JSON_RPC);
        var blank=new TurnCompletion(identity,TurnCompletion.Outcome.SUCCEEDED,"  ");
        assertNull(blank.nativeReason());
        assertTrue(blank.succeeded());
        var longReason=new TurnCompletion(identity,TurnCompletion.Outcome.FAILED,"x".repeat(500));
        assertEquals(TurnCompletion.MAX_REASON_CHARS,longReason.nativeReason().length());
        assertFalse(longReason.succeeded());
        assertThrows(NullPointerException.class,()->new TurnCompletion(null,TurnCompletion.Outcome.UNKNOWN,null));
        assertThrows(NullPointerException.class,()->new TurnCompletion(identity,null,null));
    }
    @Test void artifactSizeCannotBeNegative() { assertThrows(IllegalArgumentException.class,()->new ArtifactRef(ID,"file/1","text/plain",-1)); }
    @Test void requiredTextAndIdsAreValidated() { assertThrows(IllegalArgumentException.class,()->new SubmitTaskRequest(" ",List.of())); assertThrows(NullPointerException.class,()->new TurnInput(null,"native","hello",List.of())); }
    @Test void receiptsSerializeLowercaseWithoutJacksonInDomain() { var mapper=JsonMapper.builder().addModule(TaskStateCodec.module()).build(); assertEquals("waiting_user",mapper.valueToTree(new SubmitReceipt(ID,ID,TaskState.WAITING_USER)).get("state").asString()); }
    @Test void taskStatesUseLowercaseAtWireBoundary() { assertEquals("waiting_user",TaskStateCodec.toWire(TaskState.WAITING_USER)); assertEquals(TaskState.RECONCILING,TaskStateCodec.fromWire("reconciling")); assertThrows(IllegalArgumentException.class,()->TaskStateCodec.fromWire("RUNNING")); }
}
