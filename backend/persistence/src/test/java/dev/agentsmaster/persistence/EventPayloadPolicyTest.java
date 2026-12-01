package dev.agentsmaster.persistence;
import java.util.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
class EventPayloadPolicyTest {
 @Test void messageIdentitySurvivesWithoutRawNativeFields(){
  var payload=JsonMapper.builder().build().createObjectNode().put("text","split").put("stream","stdout").put("messageId","native-message").put("token","private");
  var safe=EventPayloadPolicy.sanitize(new EventDraft(UUID.randomUUID(),UUID.randomUUID(),1L,UUID.randomUUID(),UUID.randomUUID(),"output.delta",Instant.now(),1,"adapter",payload));
  assertEquals("native-message",safe.payload().path("messageId").asString());assertEquals(3,safe.payload().size());assertFalse(safe.payload().has("token"));
 }
 @Test void messageLifecyclePersistsOnlyIdentityAndStream(){
  var payload=JsonMapper.builder().build().createObjectNode().put("messageId","native-message").put("stream","stdout").put("text","raw full native body").put("token","private");
  for(String type:java.util.List.of("output.message.started","output.message.completed")) {
   var safe=EventPayloadPolicy.sanitize(new EventDraft(UUID.randomUUID(),UUID.randomUUID(),1L,UUID.randomUUID(),UUID.randomUUID(),type,Instant.now(),1,"adapter",payload));
   assertEquals(2,safe.payload().size());
   assertEquals("native-message",safe.payload().path("messageId").asString());
   assertEquals("stdout",safe.payload().path("stream").asString());
   assertFalse(safe.payload().has("text"));
   assertFalse(safe.payload().has("token"));
  }
 }
 @Test void unsupportedLifecycleTypeIsRejected(){
  var payload=JsonMapper.builder().build().createObjectNode().put("messageId","m");
  assertThrows(IllegalArgumentException.class,()->EventPayloadPolicy.sanitize(new EventDraft(UUID.randomUUID(),UUID.randomUUID(),1L,UUID.randomUUID(),UUID.randomUUID(),"output.message",Instant.now(),1,"adapter",payload)));
 }
 @Test void toolActivityPersistsOnlyLifecycleFieldsAndDropsArgumentsResultsAndTokens(){
  var payload=JsonMapper.builder().build().createObjectNode().put("itemId","tool-1").put("kind","commandExecution").put("text","commandExecution: started").put("command","private argument").put("token","private token").put("result","private result");
  var event=new EventDraft(UUID.randomUUID(),UUID.randomUUID(),1L,UUID.randomUUID(),UUID.randomUUID(),"tool.activity",Instant.now(),1,"adapter",payload);
  var safe=assertDoesNotThrow(()->EventPayloadPolicy.sanitize(event));assertEquals(3,safe.payload().size());assertFalse(safe.payload().has("command"));assertFalse(safe.payload().has("token"));assertFalse(safe.payload().has("result"));
 }
}
