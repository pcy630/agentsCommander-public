package dev.agentsmaster.adapter_codex;

import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Display/answer subset of the pinned ServerRequest schema. No provider login or secret input. */
public final class CodexRequestProjection {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private CodexRequestProjection(){}
    public record Projection(String nativeId,String kind,JsonNode payload,boolean supported){}
    public static Projection project(JsonNode envelope){
        var id=envelope.path("id");String kind=envelope.path("method").asString("");var params=envelope.path("params");
        if(!(id.isString()||id.isIntegralNumber())||id.toString().length()>202||kind.length()>200||!params.isObject())throw new IllegalArgumentException("Invalid request");
        var payload=JSON.createObjectNode();boolean supported=true;
        List<String> fields=switch(kind){
            case "item/commandExecution/requestApproval" -> List.of("itemId","startedAtMs","command","cwd","kind","approvalId","reason","networkApprovalContext","proposedExecpolicyAmendment","proposedNetworkPolicyAmendments");
            case "item/fileChange/requestApproval" -> List.of("itemId","startedAtMs","reason","grantRoot");
            case "item/tool/requestUserInput" -> List.of("itemId","isBlocking","questions");
            default -> List.of();
        };
        if(fields.isEmpty()){supported=false;payload.put("reason","Native request type is unsupported");}
        else {
            for(String field:fields)if(params.has(field)){
                var value=params.get(field);
                if(value.isString()||value.isIntegralNumber()||value.isBoolean()||value.isNull())payload.set(field,value.deepCopy());
                else if(field.equals("questions"))payload.set(field,JSON.createArrayNode());
                else if(field.equals("networkApprovalContext"))payload.set(field,scalars(value,List.of("host","protocol")));
                else if(field.equals("proposedExecpolicyAmendment")&&value.isArray()){
                    var safe=JSON.createArrayNode();for(var part:value){if(!part.isString()){supported=false;break;}safe.add(part);}payload.set(field,safe);
                }else if(field.equals("proposedNetworkPolicyAmendments")&&value.isArray()){
                    var safe=JSON.createArrayNode();for(var part:value)safe.add(scalars(part,List.of("action","host")));payload.set(field,safe);
                }else supported=false;
            }
            if(!params.path("itemId").isString())supported=false;
            if(kind.equals("item/tool/requestUserInput")){
                var questions=params.path("questions");Set<String> ids=new HashSet<>();
                var safeQuestions=JSON.createArrayNode();
                if(!questions.isArray()||questions.isEmpty()||questions.size()>16||!params.path("isBlocking").isBoolean())supported=false;
                for(var question:questions){
                    if(question.path("isSecret").asBoolean(false)){
                        // Secret responses are deliberately unavailable through this durable Web command path.
                        supported=false;payload.remove("questions");payload.put("reason","Secret user input requires the native interface");break;
                    }
                    if(!question.path("id").isString()||!ids.add(question.path("id").asString())||!question.path("question").isString()||!question.path("header").isString())supported=false;
                    var safeQuestion=JSON.createObjectNode();
                    for(String field:List.of("id","header","question"))if(question.path(field).isString())safeQuestion.set(field,question.get(field));
                    for(String field:List.of("isOther","isSecret"))if(question.has(field)){
                        if(question.path(field).isBoolean())safeQuestion.set(field,question.get(field));else supported=false;
                    }
                    var options=question.path("options");
                    if(options.isArray()){
                        if(options.size()>16)supported=false;var safeOptions=JSON.createArrayNode();
                        for(var option:options){var safeOption=JSON.createObjectNode();for(String field:List.of("label","description"))if(option.path(field).isString())safeOption.set(field,option.get(field).deepCopy());if(safeOption.size()!=2)supported=false;safeOptions.add(safeOption);}
                        safeQuestion.set("options",safeOptions);
                    }else if(!options.isNull()&&!options.isMissingNode())supported=false;
                    safeQuestions.add(safeQuestion);
                }
                if(payload.has("questions"))payload.set("questions",safeQuestions);
                if(!supported&&payload.has("questions")){payload.remove("questions");payload.put("reason","Malformed native user input requires the native interface");}
            }
            if(kind.equals("item/commandExecution/requestApproval")||kind.equals("item/fileChange/requestApproval")){
                payload.set("supportedDecisions",JSON.createArrayNode().add("accept").add("acceptForSession").add("decline").add("cancel"));
                if(params.has("proposedExecpolicyAmendment")||params.has("proposedNetworkPolicyAmendments"))payload.put("policyAmendmentAnswers","unsupported; use the native interface");
            }
        }
        if(!supported&&!payload.has("reason"))payload.put("reason","Malformed native request requires the native interface");
        if(JSON.writeValueAsBytes(payload).length>24000)throw new IllegalArgumentException("Request projection budget exceeded");
        return new Projection(id.toString(),kind,payload,supported);
    }
    private static tools.jackson.databind.node.ObjectNode scalars(JsonNode source,List<String> fields){var safe=JSON.createObjectNode();for(String field:fields)if(source.path(field).isString())safe.set(field,source.get(field));return safe;}
}
