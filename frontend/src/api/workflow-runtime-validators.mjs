// Generated from candidate.4 OpenAPI + workflow event schema. Do not edit.
// Ajv 8.20.0 + ajv-formats 3.0.1, standalone ESM; no dynamic code evaluation.
import ajvFormats from './runtime/ajv-formats-formats.mjs';
import ucs2length from './runtime/ucs2length.mjs';
"use strict";
export const validate = validate20;
export default validate20;
const schema31 = {"$id":"urn:workflow:runtime-roots","$defs":{"FutureAdmissionRequest":{"type":"object","additionalProperties":false,"required":["expectedExecutionRevision","activationId"],"properties":{"expectedExecutionRevision":{"type":"integer","format":"int64","minimum":0},"activationId":{"type":"string","format":"uuid"}}},"FutureAdmissionGrant":{"type":"object","additionalProperties":false,"required":["activationId","projectId","conversationId","expectedExecutionRevision","grantedAt","revokedAt"],"properties":{"activationId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"conversationId":{"type":"string","format":"uuid"},"expectedExecutionRevision":{"type":"integer","format":"int64","minimum":0},"grantedAt":{"type":"string","format":"date-time"},"revokedAt":{"type":["string","null"],"format":"date-time"}}},"WorkspaceFileEntry":{"type":"object","additionalProperties":false,"required":["name","path","kind","sizeBytes","downloadable"],"properties":{"name":{"type":"string"},"path":{"type":"string"},"kind":{"type":"string","enum":["DIRECTORY","FILE","UNAVAILABLE"]},"sizeBytes":{"type":["integer","null"],"minimum":0},"downloadable":{"type":"boolean"}}},"WorkspaceDownloadLimits":{"type":"object","additionalProperties":false,"required":["maxFiles","maxTotalBytes"],"properties":{"maxFiles":{"type":"integer","const":100},"maxTotalBytes":{"type":"integer","const":104857600}}},"WorkspaceFilesListing":{"type":"object","additionalProperties":false,"required":["path","entries","nextOffset","limits"],"properties":{"path":{"type":"string"},"entries":{"type":"array","maxItems":200,"items":{"$ref":"#/$defs/WorkspaceFileEntry"}},"nextOffset":{"type":["integer","null"],"minimum":0},"limits":{"$ref":"#/$defs/WorkspaceDownloadLimits"}}},"WorkspaceDownloadRequest":{"type":"object","additionalProperties":false,"required":["paths"],"properties":{"paths":{"type":"array","minItems":1,"maxItems":100,"uniqueItems":true,"items":{"type":"string","minLength":1,"maxLength":4096}}}},"ServerStatusView":{"type":"object","additionalProperties":false,"required":["stale","storage"],"properties":{"sampledAt":{"type":["string","null"],"format":"date-time"},"ageSeconds":{"type":["integer","null"],"minimum":0},"stale":{"type":"boolean"},"cpu":{"anyOf":[{"$ref":"#/$defs/ServerCpuView"},{"type":"null"}]},"memory":{"anyOf":[{"$ref":"#/$defs/ServerMemoryView"},{"type":"null"}]},"storage":{"type":"array","maxItems":16,"items":{"$ref":"#/$defs/ServerStorageView"}},"runnerHeartbeatAt":{"type":["string","null"],"format":"date-time"}}},"ServerCpuView":{"type":"object","additionalProperties":false,"properties":{"cores":{"type":["integer","null"]},"usagePercent":{"type":["number","null"]},"loadAverage":{"type":["array","null"],"items":{"type":"number"}}}},"ServerMemoryView":{"type":"object","additionalProperties":false,"required":["totalBytes","usedBytes","availableBytes"],"properties":{"totalBytes":{"type":"integer","minimum":0},"usedBytes":{"type":"integer","minimum":0},"availableBytes":{"type":"integer","minimum":0},"usagePercent":{"type":["number","null"]}}},"ServerStorageView":{"type":"object","additionalProperties":false,"required":["name"],"properties":{"name":{"type":"string","minLength":1},"totalBytes":{"type":["integer","null"]},"usedBytes":{"type":["integer","null"]},"availableBytes":{"type":["integer","null"]},"usagePercent":{"type":["number","null"]},"error":{"type":["string","null"]}}},"ProjectView":{"type":"object","additionalProperties":false,"required":["projectId","name","canonicalDirectory"],"properties":{"projectId":{"type":"string","format":"uuid"},"name":{"type":"string","minLength":1},"canonicalDirectory":{"type":"string","minLength":1},"origin":{"type":["string","null"]},"defaultProviderId":{"type":["string","null"]},"defaultModelId":{"type":["string","null"]},"pinned":{"type":"boolean","description":"True when the project sits in the rail's pinned block"}}},"ProjectPatch":{"type":"object","additionalProperties":false,"required":["pinned"],"properties":{"pinned":{"type":"boolean"}}},"ConversationView":{"type":"object","additionalProperties":false,"required":["conversationId","projectId","providerId","title","titleSource","executionState","executionRevision","archived","lastUsedAt","deletedAt","awaitingReview"],"properties":{"conversationId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"providerId":{"type":"string","minLength":1},"title":{"type":"string","minLength":1},"titleSource":{"type":"string","description":"PLACEHOLDER = nobody named it yet, AUTO = the first accepted message, MANUAL = a person","enum":["PLACEHOLDER","AUTO","MANUAL"]},"modelId":{"type":["string","null"],"description":"The conversation's default model; null means the CLI's own"},"thoughtLevel":{"type":["string","null"],"description":"The provider's own thinking-effort token (ACP thought_level, Codex effort); null means its default"},"executionState":{"type":"string","enum":["LEGACY","EDITABLE","LOCKED"],"description":"LEGACY = created before the first-send lock existed and keeps the old rules; EDITABLE = not yet admitted, its choices may change; LOCKED = the first accepted message froze model and effort for the whole conversation."},"executionRevision":{"type":"integer","minimum":0,"description":"Bumped on every execution change and on lock. A submit sends the revision it edited against; a mismatch is a conflict."},"executionLockedAt":{"type":["string","null"],"format":"date-time"},"executionLockedByRunId":{"type":["string","null"],"format":"uuid"},"archived":{"type":"boolean"},"lastUsedAt":{"type":"string","format":"date-time","description":"The last accepted new message that counts for ordering. An explicit open or legacy touch, an accepted decision answer, restore, replayed key, SENDING repeat, background output and polling never move it."},"deletedAt":{"type":["string","null"],"format":"date-time","description":"Null while active; the moment the conversation was moved to the recycle bin otherwise. Trashed history and attachments are kept and can be restored."},"awaitingReview":{"type":"boolean","description":"True only while a decision of a RUNNING or WAITING run is still answerable: deliveryState QUEUED, answer absent, run live. SENDING, DELIVERED, EXPIRED and UNSUPPORTED do not light the review dot."},"createdAt":{"type":"string","format":"date-time"},"updatedAt":{"type":"string","format":"date-time"}}},"AttachmentView":{"type":"object","additionalProperties":false,"description":"One uploaded file. `storageKey` is deliberately absent: the server resolves the physical file from `attachmentId`, and no route ever names a path.","required":["attachmentId","fileName","kind","mime","sizeBytes","sha256","status","expiresAt"],"properties":{"attachmentId":{"type":"string","format":"uuid"},"fileName":{"type":"string","description":"The display name only; it never selects a path"},"kind":{"type":"string","enum":["image","file","archive"]},"mime":{"type":"string"},"sizeBytes":{"type":"integer","format":"int64","minimum":0},"sha256":{"type":"string","description":"Lowercase hex digest of the stored bytes"},"status":{"type":"string","enum":["UPLOADING","READY","FAILED","DELETING","DELETED"]},"expiresAt":{"type":"string","format":"date-time","description":"Draft expiry. A bound attachment is kept with the conversation and is not collected by this deadline."}}},"AttachmentPolicyView":{"type":"object","additionalProperties":false,"description":"Server-owned upload limits. The client reads these instead of hard-coding them.","required":["maxFilesPerMessage","maxFileBytes","maxMessageBytes","maxImageBytes","draftTtlSeconds","imageMimeTypes","fileExtensions"],"properties":{"maxFilesPerMessage":{"type":"integer","minimum":1,"example":8},"maxFileBytes":{"type":"integer","format":"int64","minimum":1,"example":10485760},"maxMessageBytes":{"type":"integer","format":"int64","minimum":1,"example":33554432},"maxImageBytes":{"type":"integer","format":"int64","minimum":1,"example":4194304},"draftTtlSeconds":{"type":"integer","format":"int64","minimum":1,"example":86400},"imageMimeTypes":{"type":"array","items":{"type":"string","enum":["image/png","image/jpeg","image/webp"]}},"fileExtensions":{"type":"array","description":"Lowercase extensions with the dot, exactly as the server compares them. SVG stays a text/code attachment and is never rendered as an executable preview.","items":{"type":"string","enum":[".zip",".tar",".gz",".tgz",".7z",".rar",".txt",".md",".markdown",".json",".yaml",".yml",".csv",".log",".xml",".html",".css",".js",".mjs",".cjs",".ts",".tsx",".jsx",".py",".java",".kt",".go",".rs",".c",".h",".cpp",".hpp",".cs",".rb",".php",".sh",".ps1",".sql",".toml",".ini",".conf",".gradle",".properties",".svg"]}}}},"MessageView":{"type":"object","additionalProperties":false,"required":["messageId","conversationId","role","body","ordinal","attachments","segments"],"properties":{"messageId":{"type":"string","format":"uuid"},"conversationId":{"type":"string","format":"uuid"},"runId":{"type":["string","null"],"format":"uuid"},"role":{"type":"string","enum":["user","agent","system"]},"body":{"type":"string"},"ordinal":{"type":"integer","minimum":1},"runRevision":{"type":["integer","null"],"description":"The run event this message was projected at. `body` covers the run's visible text up to and including this revision and nothing after it, which is the coverage a reader uses when the message has no segments."},"createdAt":{"type":"string","format":"date-time"},"attachments":{"type":"array","description":"Always present; empty when the message carries none. The order is the order the user sent.","items":{"$ref":"#/$defs/AttachmentView"}},"segments":{"type":"array","description":"Always present; empty when the stored body cannot be reproduced from this run's events. An agent message's answer split into contiguous stretches, oldest first. Text order is revision order: stretches are never regrouped by identity, so joining them reproduces the body byte for byte whenever this array is non-empty. The server omits every segment (rather than shortening the answer) when the events no longer reproduce the saved body. Reasoning (`stream=thought`) is never part of it. Coverage: with segments, each native message is covered up to its own `lastRevision`; with an empty array the saved `body` is the whole answer up to `runRevision`, so a reader keeps deltas at or below that revision out of its draft instead of matching them by native identity.","items":{"$ref":"#/$defs/MessageSegment"}}}},"MessageSegment":{"type":"object","additionalProperties":false,"required":["segmentId","text","firstRevision","lastRevision"],"properties":{"segmentId":{"type":"string","description":"Stable identity of this stretch: `rev:` plus `firstRevision`, the revision of the first visible text it contributes. Unique inside the run by construction and independent of the provider's identifiers, which may be absent, repeated, or may themselves spell a value a suffix rule would collide with. A metadata statement never becomes a first revision, so a late phase cannot rename a stretch."},"messageId":{"type":["string","null"],"description":"The provider's own message identity for this stretch. Not the row's MessageView.messageId, which is a server-side UUID; the two are never interchangeable, and the saved range of this stretch is firstRevision..lastRevision."},"phase":{"type":["string","null"],"enum":["commentary","partial_answer","final_answer",null],"description":"The provider's own phase for this message, verbatim. Null means the provider never declared one — it does not mean commentary and it does not mean final."},"text":{"type":"string"},"firstRevision":{"type":"integer","format":"int64","minimum":1,"description":"The first run-event revision this stretch covers."},"lastRevision":{"type":"integer","format":"int64","minimum":1,"description":"The last run-event revision this stretch covers. A metadata revision (a phase stated at the message's end boundary) is inside the range and adds no text. Everything after this revision is not part of the saved message, which is what lets a reader keep streaming a later native message without clearing what is already stored."}}},"RunEventFrame":{"type":"object","additionalProperties":false,"required":["eventId","runId","revision","type","occurredAt","payload"],"properties":{"eventId":{"type":"string","format":"uuid"},"runId":{"type":"string","format":"uuid"},"revision":{"type":"integer","format":"int64","minimum":1,"description":"The run-local cursor: it orders the run's events and is the next request's `after`."},"type":{"type":"string","minLength":1},"occurredAt":{"type":"string","format":"date-time"},"payload":{"type":"object","description":"The bounded projection the writer stored, never the provider's raw frame."}}},"RunEventPage":{"type":"object","additionalProperties":false,"required":["conversationId","runId","run","after","nextAfter","hasMore","complete","events"],"properties":{"conversationId":{"type":"string","format":"uuid"},"runId":{"type":"string","format":"uuid"},"run":{"$ref":"#/$defs/RunView"},"after":{"type":"integer","format":"int64","minimum":0,"description":"The requested cursor, echoed back."},"nextAfter":{"type":"integer","format":"int64","minimum":0,"description":"The revision of the last event in this page, or `after` when the page is empty."},"hasMore":{"type":"boolean","description":"Whether anything is committed after `nextAfter`. Not inferred from having seen a terminal event."},"complete":{"type":"boolean","description":"`hasMore` is false and the run is ENDED: everything the run ever wrote has been read."},"events":{"type":"array","items":{"$ref":"#/$defs/RunEventFrame"}}}},"RunView":{"type":"object","additionalProperties":false,"required":["runId","projectId","conversationId","admissionSeq","state","revision","outputComplete"],"properties":{"runId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"conversationId":{"type":"string","format":"uuid"},"admissionSeq":{"type":"integer","minimum":1},"state":{"type":"string","enum":["QUEUED","RUNNING","WAITING","STOPPING","ENDED"]},"endReason":{"type":["string","null"],"enum":["COMPLETED","FAILED","CANCELLED","INTERRUPTED","CRASHED","OUTPUT_LOST","CONFIG_MISMATCH","UNSUPPORTED","UNKNOWN",null]},"nativeOutcome":{"type":["string","null"]},"revision":{"type":"integer","minimum":0},"outputComplete":{"type":"boolean"},"startedAt":{"type":["string","null"],"format":"date-time"},"stopRequestedAt":{"type":["string","null"],"format":"date-time"},"stoppedAt":{"type":["string","null"],"format":"date-time"},"endedAt":{"type":["string","null"],"format":"date-time"}}},"PermissionAnswer":{"type":"object","additionalProperties":false,"description":"One option the stored question offered. The client names the choice; it never writes the wording sent to the agent.","required":["optionId"],"properties":{"optionId":{"type":"string","minLength":1,"description":"An id the stored row offered. Any other id is a 400 INVALID_REQUEST, so this cannot be used to inject an option the agent never asked about."}}},"TextAnswer":{"type":"object","additionalProperties":false,"description":"One free-text answer, accepted only where the stored question allowed text.","required":["text"],"properties":{"text":{"type":"string","minLength":1,"pattern":"\\S","description":"Kept exactly as typed, inner line breaks and spaces included. A blank value is not an answer: it is a 400 INVALID_REQUEST, not an empty string delivered to the agent."}}},"QuestionAnswer":{"description":"Exactly one of the two shapes, never both and never a bare string.","oneOf":[{"$ref":"#/$defs/PermissionAnswer"},{"$ref":"#/$defs/TextAnswer"}]},"FormAnswer":{"type":"object","additionalProperties":false,"description":"One answer per question. The key set must equal the question ids exactly: a missing question is refused, and so is an extra one.","required":["answers"],"properties":{"answers":{"type":"object","minProperties":1,"propertyNames":{"minLength":1},"additionalProperties":{"$ref":"#/$defs/QuestionAnswer"}}}},"DecisionAnswerValue":{"description":"One complete answer: {optionId} for a permission request, {answers:{questionId:...}} for a form. A bare string is never one of these.","oneOf":[{"$ref":"#/$defs/PermissionAnswer"},{"$ref":"#/$defs/FormAnswer"}]},"StoredPermissionAnswer":{"type":"object","additionalProperties":false,"description":"The canonical answer actually written to the process for a permission request.","required":["kind","optionId"],"properties":{"kind":{"type":"string","enum":["permission"]},"optionId":{"type":"string","minLength":1}}},"StoredFormAnswer":{"type":"object","additionalProperties":false,"description":"The canonical answer written for a form: the labels the agent itself offered, one element per question because this product asks single-choice or free-text questions only.","required":["kind","answers"],"properties":{"kind":{"type":"string","enum":["questions"]},"answers":{"type":"object","minProperties":1,"additionalProperties":{"type":"array","minItems":1,"maxItems":1,"items":{"type":"string"}}}}},"StoredDecisionAnswer":{"description":"The answer a row holds after delivery, never the request shape: the server normalized it into {kind,optionId} or {kind:'questions',answers}. A pre-V25 row keeps its historical {optionId} or {text} encoding. Null while the question is unanswered.","oneOf":[{"$ref":"#/$defs/StoredPermissionAnswer"},{"$ref":"#/$defs/StoredFormAnswer"},{"$ref":"#/$defs/PermissionAnswer"},{"$ref":"#/$defs/TextAnswer"},{"type":"null"}]},"DecisionView":{"type":"object","additionalProperties":false,"required":["decisionId","runId","kind","question","deliveryState"],"properties":{"decisionId":{"type":"string","format":"uuid"},"runId":{"type":"string","format":"uuid"},"kind":{"type":"string","minLength":1,"maxLength":40,"description":"The stored native kind. Bounded like the column: the repository refuses anything longer than 40 characters, so every value this view can carry fits."},"question":{"type":"string","minLength":1,"maxLength":65536,"description":"The stored question text, non-blank and bounded to 65536 characters — the same limit the repository enforces when the row is written."},"options":{"type":"array","description":"The options the row stored, verbatim. A row that predates V25 keeps its own ids and labels, and a native option may carry fields this contract does not name, so items are open objects with a required id rather than a closed DecisionOption.","items":{"type":"object","additionalProperties":true,"required":["id"],"properties":{"id":{"type":"string","minLength":1},"label":{"type":"string"},"description":{"type":"string"}}}},"questions":{"type":"array","items":{"$ref":"#/$defs/DecisionQuestion"},"description":"The complete native form; empty for a permission request or a pre-V25 row"},"answer":{"$ref":"#/$defs/StoredDecisionAnswer","description":"The normalized answer the row holds, or null while it is still unanswered. This is not the request shape: the server wrote {kind,optionId} or {kind:'questions',answers} and the console reads it back as stored."},"deliveryState":{"type":"string","enum":["QUEUED","SENDING","DELIVERED","EXPIRED","UNSUPPORTED"]},"requestedAt":{"type":"string","format":"date-time"},"answeredAt":{"type":["string","null"],"format":"date-time"}}},"DecisionQuestion":{"type":"object","additionalProperties":false,"required":["id","question"],"properties":{"id":{"type":"string","minLength":1},"header":{"type":"string"},"question":{"type":"string","minLength":1},"options":{"type":"array","items":{"$ref":"#/$defs/DecisionOption"}},"allowText":{"type":"boolean"},"isSecret":{"type":"boolean"}}},"DecisionOption":{"type":"object","additionalProperties":false,"required":["id","label"],"properties":{"id":{"type":"string","minLength":1},"label":{"type":"string","minLength":1},"description":{"type":"string"}}},"RunCursor":{"type":"object","additionalProperties":false,"required":["runId","revision"],"properties":{"runId":{"type":"string","format":"uuid"},"revision":{"type":"integer","minimum":0}}},"ConversationSnapshot":{"type":"object","additionalProperties":false,"required":["conversation","project","runs","messages","decisions","closedDecisions","cursors"],"properties":{"conversation":{"$ref":"#/$defs/ConversationView"},"project":{"$ref":"#/$defs/ProjectView"},"runs":{"description":"Newest first. The recent page plus every started run that has not ended, deduplicated by runId: a long queue cannot push out the run that is producing output.","type":"array","items":{"$ref":"#/$defs/RunView"}},"messages":{"type":"array","items":{"$ref":"#/$defs/MessageView"}},"decisions":{"type":"array","description":"The questions still waiting for an answer (QUEUED or SENDING). A closed one is never repeated here.","items":{"$ref":"#/$defs/DecisionView"}},"closedDecisions":{"type":"array","description":"A bounded window of history: the 50 newest DELIVERED and EXPIRED questions of the conversation, newest first (answeredAt, then requestedAt for a row that expired unanswered, then decisionId). Read-only — reading one never re-delivers or re-expires it. UNSUPPORTED rows are not included because nothing was ever answerable there. This is a window, not a page: there is no cursor to walk further back.","maxItems":50,"items":{"$ref":"#/$defs/DecisionView"}},"cursors":{"type":"array","items":{"$ref":"#/$defs/RunCursor"}}}},"MessagePage":{"type":"object","additionalProperties":false,"required":["messages"],"properties":{"messages":{"type":"array","items":{"$ref":"#/$defs/MessageView"}},"nextBefore":{"type":["integer","null"]}}},"AdmittedRun":{"type":"object","additionalProperties":false,"required":["conversationId","runId","admissionSeq","replay"],"properties":{"conversationId":{"type":"string","format":"uuid"},"runId":{"type":"string","format":"uuid"},"admissionSeq":{"type":"integer","minimum":1},"replay":{"type":"boolean"}}},"StopReceipt":{"type":"object","additionalProperties":false,"required":["runId","status"],"properties":{"runId":{"type":"string","format":"uuid"},"status":{"type":"string","enum":["stopped","already-ended","unconfirmed"]}}},"ProviderView":{"type":"object","additionalProperties":false,"required":["providerId","displayName","protocol","executable","supportedApprovalModes"],"properties":{"providerId":{"type":"string","minLength":1},"displayName":{"type":"string","minLength":1},"protocol":{"type":"string","minLength":1},"executable":{"type":"string","minLength":1},"supportedApprovalModes":{"type":"array","items":{"type":"string"}},"capabilities":{"type":["object","null"],"additionalProperties":{"$ref":"#/$defs/ProviderCapabilityView"},"description":"The adapter's capability declarations keyed by the shared Capability names (MESSAGE_STREAM, REASONING_PUBLIC, TOOL_EVENTS, APPROVAL, USER_INPUT, RESUME, INTERRUPT_NATIVE, ATTACHMENTS, USAGE, HISTORY_REPLAY). A key the map does not name is UNVERIFIED, not unsupported. Null means the provider declares nothing. These are declarations under capabilityBaselineVersion, not results for the current account or run."},"capabilityBaselineVersion":{"type":["string","null"],"description":"The pinned CLI version the capability statements were made against."}}},"Providers":{"type":"object","additionalProperties":false,"required":["providers"],"properties":{"providers":{"type":"array","items":{"$ref":"#/$defs/ProviderView"}}}},"RegisterProjectRequest":{"type":"object","additionalProperties":false,"required":["directory","providerId"],"properties":{"directory":{"type":"string","minLength":1},"name":{"type":"string","minLength":1},"providerId":{"type":"string"},"modelId":{"type":"string"},"createMissing":{"type":"boolean","description":"Create the directory when it does not exist. Only honoured under agentsmaster.projects.dir; otherwise DIRECTORY_OUTSIDE_ROOT."}}},"InspectLocalProjectRequest":{"type":"object","additionalProperties":false,"required":["folderName"],"properties":{"folderName":{"type":"string","minLength":1,"description":"One folder name under the configured projects root. No separators, no absolute path, no '.' or '..'."}}},"LocalDirectoryView":{"type":"object","additionalProperties":false,"required":["state","folderName"],"properties":{"state":{"$ref":"#/$defs/LocalDirectoryState"},"folderName":{"type":"string","minLength":1},"canonicalDirectory":{"type":["string","null"],"description":"The resolved physical path, present when the folder exists. It is the server's answer, never a client input."},"projectId":{"type":["string","null"],"format":"uuid","description":"Set only for REGISTERED: the project that already claims this directory."}}},"LocalDirectoryState":{"type":"string","enum":["MISSING","EXISTS_UNREGISTERED","REGISTERED"]},"CreateLocalProjectRequest":{"type":"object","additionalProperties":false,"required":["folderName"],"properties":{"folderName":{"type":"string","minLength":1},"name":{"type":"string","minLength":1,"description":"The project name; the folder name when absent."},"providerId":{"type":"string","description":"Required when a new project is created; ignored when the folder is already registered."},"acceptExisting":{"type":"boolean","description":"Confirms that an existing non-empty folder may be adopted as a project. Without it an EXISTS_UNREGISTERED folder answers 409 DIRECTORY_CONFIRMATION_REQUIRED."}}},"UpdateExecutionRequest":{"type":"object","additionalProperties":false,"properties":{"modelId":{"type":["string","null"]},"thoughtLevel":{"type":["string","null"]}}},"CatalogRefreshRequest":{"type":"object","additionalProperties":false,"required":["projectId"],"properties":{"projectId":{"type":"string","format":"uuid"},"requestedModelId":{"type":"string","description":"Observe this model's own thinking levels rather than the context default."}}},"CatalogRefreshView":{"type":"object","additionalProperties":false,"required":["providerId","state"],"properties":{"providerId":{"type":"string","minLength":1},"state":{"$ref":"#/$defs/CatalogState"},"discoveryId":{"type":["string","null"],"format":"uuid","description":"Identifies this observation; a merged request answers the running one."}}},"CatalogState":{"type":"string","enum":["NOT_OBSERVED","LOADING","READY","FAILED","WAITING"],"description":"WAITING means the project has a live run and discovery did not compete for its single writer."},"ProviderCatalogView":{"type":"object","additionalProperties":false,"required":["providerId","state","models","thoughtLevels"],"properties":{"providerId":{"type":"string","minLength":1},"state":{"$ref":"#/$defs/CatalogState"},"stale":{"type":"boolean","description":"True when the last successful observation is older than the cache TTL; the list is still shown, marked as old."},"error":{"type":["string","null"],"description":"Why the last discovery failed. A failure never erases the last successful list."},"modelId":{"type":["string","null"],"description":"The model these thinking levels belong to; null means the context default."},"cliVersion":{"type":["string","null"]},"source":{"type":["string","null"],"enum":["session","model-list",null]},"observedAt":{"type":["string","null"],"format":"date-time"},"models":{"type":"array","items":{"$ref":"#/$defs/CatalogEntry"}},"thoughtLevels":{"type":"array","items":{"$ref":"#/$defs/CatalogEntry"}},"diagnostics":{"oneOf":[{"$ref":"#/$defs/ProviderCatalogDiagnosticsView"},{"type":"null"}],"description":"Structured facts about the last probe, or null when this process has not run one. It describes the probe, not the catalogue: a failed probe may keep the last successful list, so observedAt still describes that older list while diagnostics.checkedAt describes the failed attempt."}}},"ProviderCatalogDiagnosticsView":{"type":"object","additionalProperties":false,"description":"Where the last catalog probe got its facts. Every field may be null, and null always means this probe did not establish it - never a default. No field carries a credential, a raw stderr line or a plugin stack trace.","properties":{"errorCode":{"type":["string","null"],"description":"Stable machine code for a failed probe (provider_not_installed, provider_launch_failed, provider_handshake_failed, catalog_discovery_failed, catalog_discovery_timed_out, catalog_stop_unconfirmed). The human sentence stays in the catalogue error field."},"checkedAt":{"type":["string","null"],"format":"date-time","description":"When the probe ended. It is not an account-verification time and not the catalogue observation time."},"executablePath":{"type":["string","null"],"description":"The program this probe actually resolved and started; a configured command name is never reported here as a found path."},"cliVersionSource":{"type":["string","null"],"enum":["cli-version-command","package-metadata","protocol",null],"description":"Which fact produced the top-level cliVersion. A bridge handshake version is never used as the CLI version."},"runtimeUser":{"type":["string","null"],"description":"The OS user the backend process runs as."},"configHome":{"type":["string","null"],"description":"The effective configuration root for that user (for DSH: DSH_HOME). Never the contents of a credential file."},"profile":{"type":["string","null"],"description":"The profile actually started (for DSH: acp)."},"persistenceRoot":{"type":["string","null"],"description":"The root the CLI persists sessions under. One session id is never reported as the root."}}},"ProviderCapabilityView":{"type":"object","additionalProperties":false,"required":["support"],"properties":{"support":{"type":"string","enum":["SUPPORTED","UNSUPPORTED","UNVERIFIED"]},"detail":{"type":["string","null"],"description":"A short de-identified explanation of the evidence scope."}},"description":"One capability as the adapter declared it under the named baseline. It is a statement about the dialect and this adapter, not about the current account, model or run."},"CatalogEntry":{"type":"object","additionalProperties":false,"required":["id","label","isDefault"],"properties":{"id":{"type":"string","minLength":1},"label":{"type":"string","minLength":1},"description":{"type":["string","null"]},"isDefault":{"type":"boolean"},"thoughtLevels":{"type":"array","description":"This model's own thinking levels. Present on model entries only; the provider's list is not a global menu.","items":{"$ref":"#/$defs/CatalogEntry"}}}},"CreateConversationRequest":{"type":"object","additionalProperties":false,"required":["projectId"],"properties":{"projectId":{"type":"string","format":"uuid"},"providerId":{"type":"string"},"title":{"type":"string","minLength":1}}},"SubmitMessageRequest":{"type":"object","additionalProperties":false,"description":"Nothing is unconditionally required: text or at least one attachment must be present, and the admission transaction enforces that pair because it can see both facts.","properties":{"text":{"type":"string","maxLength":65536,"description":"An empty string is allowed only when `attachmentIds` is non-empty; the server refuses an empty turn with neither."},"attachmentIds":{"type":"array","maxItems":8,"uniqueItems":true,"description":"Uploaded attachment ids in user-visible order; the admission transaction binds exactly this order.","items":{"type":"string","format":"uuid"}},"execution":{"type":"object","additionalProperties":false,"properties":{"requestedModelId":{"type":"string"},"approvalMode":{"type":"string","enum":["on-request","read-only","full-access"]},"thoughtLevel":{"type":"string","description":"The provider's own effort token; absent means the conversation's default, then the CLI's"},"selectionRevision":{"type":"integer","minimum":0,"description":"The conversation.executionRevision the page edited against. The server refuses a stale value instead of freezing choices the user did not see."}}}}},"GitChange":{"type":"object","required":["path","staged","unstaged","kind"],"properties":{"path":{"type":"string"},"originalPath":{"type":["string","null"]},"staged":{"type":"string","description":"porcelain v2 index column: '.' none, '?' untracked"},"unstaged":{"type":"string"},"kind":{"type":"string","enum":["ADDED","MODIFIED","DELETED","RENAMED","COPIED","TYPE_CHANGED","UNMERGED","UNTRACKED"]}}},"GitStatus":{"type":"object","required":["head","revision","observedAt","truncated","changes"],"properties":{"head":{"type":["string","null"]},"revision":{"type":"integer","format":"int64"},"observedAt":{"type":"string","format":"date-time"},"truncated":{"type":"boolean"},"changes":{"type":"array","items":{"$ref":"#/$defs/GitChange"}}}},"GitDiff":{"type":"object","required":["path","staged","text","binary","truncated"],"properties":{"path":{"type":"string"},"staged":{"type":"boolean"},"text":{"type":"string"},"binary":{"type":"boolean"},"truncated":{"type":"boolean"}}},"QueueState":{"type":"object","additionalProperties":false,"description":"The queue as committed rows, never a per-run view. `ready` says the startup inventory was read, so `paused=false` is possible at all; `occupyingRuns` is the durable capacity predicate of the design (started, and either not ended or not proven stopped), and `pendingCleanupRuns` counts runs whose ending or stop fact is not durable yet.","required":["paused","ready","queuedRuns","occupyingRuns","pendingCleanupRuns","dispatched"],"properties":{"paused":{"type":"boolean"},"ready":{"type":"boolean"},"queuedRuns":{"type":"integer","format":"int64","minimum":0},"occupyingRuns":{"type":"integer","format":"int64","minimum":0},"pendingCleanupRuns":{"type":"integer","format":"int64","minimum":0},"dispatched":{"type":"integer","format":"int64","minimum":0}}},"Error":{"type":"object","additionalProperties":false,"properties":{"code":{"type":"string","enum":["INVALID_REQUEST","ATTACHMENT_LIMIT_EXCEEDED","DIRECTORY_NOT_FOUND","DIRECTORY_NOT_A_DIRECTORY","EXECUTION_CONFIG_REQUIRED","EXECUTION_MODEL_UNAVAILABLE","EXECUTION_MODE_NOT_DECLARED","EXECUTION_ADMISSION_BLOCKED","DIRECTORY_OUTSIDE_ROOT","DIRECTORY_UNREADABLE","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND","IDEMPOTENCY_CONFLICT","STATE_CONFLICT","ATTACHMENT_NOT_READY","STALE_RUNTIME_EPOCH","CURSOR_EXPIRED","ARTIFACT_EXPIRED","INSPECTION_EXPIRED","GONE","PAYLOAD_TOO_LARGE","MEDIA_TYPE_UNSUPPORTED","RATE_LIMITED","RUNTIME_UNAVAILABLE"]},"message":{"type":"string","minLength":1},"snapshotRequired":{"type":"boolean"},"retryable":{"type":"boolean"},"runId":{"type":["string","null"],"format":"uuid"}},"required":["code","message","retryable"]},"LoginRequest":{"type":"object","additionalProperties":false,"properties":{"password":{"type":"string","minLength":1,"maxLength":1024},"totp":{"type":"string","pattern":"^[0-9]{6}$"},"recoveryCode":{"type":"string","minLength":32,"maxLength":128}},"required":["password"],"oneOf":[{"required":["totp"],"not":{"required":["recoveryCode"]}},{"required":["recoveryCode"],"not":{"required":["totp"]}}]},"AuthSession":{"type":"object","additionalProperties":false,"properties":{"actorId":{"type":["string","null"],"format":"uuid"},"csrfToken":{"type":"string","minLength":1},"expiresAt":{"type":["string","null"],"format":"date-time"},"authenticated":{"type":"boolean"}},"required":["actorId","csrfToken","expiresAt","authenticated"]},"CommandReceipt":{"type":"object","additionalProperties":false,"properties":{"commandId":{"type":"string","format":"uuid"},"status":{"type":"string","minLength":1}},"required":["commandId","status"]},"ApprovalAnswer":{"type":"object","additionalProperties":false,"properties":{"runtimeEpoch":{"type":"integer","minimum":0,"format":"int64"},"answer":{}},"required":["runtimeEpoch","answer"]},"ProjectFolderRoot":{"type":"object","additionalProperties":false,"properties":{"rootId":{"type":"string","minLength":1,"maxLength":64},"displayName":{"type":"string","minLength":1,"maxLength":200},"canBrowse":{"type":"boolean"},"canCreate":{"type":"boolean"}},"required":["rootId","displayName","canBrowse","canCreate"]},"ProjectFolderBootstrap":{"type":"object","additionalProperties":false,"properties":{"roots":{"type":"array","items":{"$ref":"#/$defs/ProjectFolderRoot"}},"browseLimit":{"type":"integer","minimum":1,"maximum":200},"folderNameMaxLength":{"type":"integer","minimum":1,"maximum":80}},"required":["roots","browseLimit","folderNameMaxLength"]},"ProjectFolderBrowseRequest":{"type":"object","additionalProperties":false,"properties":{"rootId":{"type":"string","minLength":1,"maxLength":64},"relativePath":{"type":"string","maxLength":1024},"cursor":{"anyOf":[{"type":"string","maxLength":255},{"type":"null"}]}},"required":["rootId","relativePath"]},"ProjectFolderEntry":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string","minLength":1,"maxLength":255},"kind":{"type":"string","enum":["directory","file","other"]},"hasChildren":{"type":"boolean"}},"required":["name","kind","hasChildren"]},"ProjectFolderListing":{"type":"object","additionalProperties":false,"properties":{"rootId":{"type":"string","minLength":1,"maxLength":64},"relativePath":{"type":"string","maxLength":1024},"entries":{"type":"array","items":{"$ref":"#/$defs/ProjectFolderEntry"}},"nextCursor":{"anyOf":[{"type":"string","maxLength":512},{"type":"null"}]}},"required":["rootId","relativePath","entries","nextCursor"]},"ProjectFolderMkdirRequest":{"type":"object","additionalProperties":false,"properties":{"rootId":{"type":"string","minLength":1,"maxLength":64},"relativePath":{"type":"string","maxLength":1024},"name":{"type":"string","minLength":1,"maxLength":80}},"required":["rootId","relativePath","name"]},"ProjectFolderCreated":{"type":"object","additionalProperties":false,"properties":{"rootId":{"type":"string","minLength":1,"maxLength":64},"relativePath":{"type":"string","maxLength":1024},"created":{"type":"boolean"}},"required":["rootId","relativePath","created"]},"ProjectProvisionRequest":{"type":"object","additionalProperties":false,"properties":{"rootId":{"type":"string","minLength":1,"maxLength":64},"relativePath":{"type":"string","maxLength":1024},"name":{"type":"string","minLength":1,"maxLength":200},"agentId":{"type":"string","format":"uuid"}},"required":["rootId","relativePath","name","agentId"]},"ProjectFolderProjectRequest":{"type":"object","additionalProperties":false,"description":"One composite intent: create exactly one new folder segment under parentRelativePath, then provision that new directory as the project source. The source root itself is a legal parent here because the new folder becomes the source.","properties":{"rootId":{"type":"string","minLength":1,"maxLength":64},"parentRelativePath":{"type":"string","maxLength":1024},"newFolderName":{"type":"string","minLength":1,"maxLength":80},"name":{"type":"string","minLength":1,"maxLength":200},"agentId":{"type":"string","format":"uuid"}},"required":["rootId","parentRelativePath","newFolderName","name","agentId"]},"WorkspaceAgentBindingRequest":{"type":"object","additionalProperties":false,"properties":{"agentId":{"type":"string","format":"uuid"}},"required":["agentId"]},"ProjectOperationStatus":{"type":"string","enum":["REQUESTED","WAITING_FOR_IDLE","RUNNING","VERIFYING","SUCCEEDED","FAILED"]},"ProjectOperationAccepted":{"type":"object","additionalProperties":false,"properties":{"operationId":{"type":"string","format":"uuid"},"status":{"$ref":"#/$defs/ProjectOperationStatus"}},"required":["operationId","status"]},"ProjectOperation":{"type":"object","additionalProperties":false,"description":"One accepted project operation with the exact source/agent identity it was bound to. BROWSE and MKDIR never wait for idle and never fence the runtime; PROVISION, BIND_AGENT and CREATE_FOLDER_PROJECT hold the single global fence until the copy is ready. CREATE_FOLDER_PROJECT creates newFolderName under relativePath, provisions that new directory and returns it in folder. workspaceCopyId and sessionId stay null until the copy is physically registered and the single session exists; a failure carries a specific errorCode instead of a guessed state.","properties":{"operationId":{"type":"string","format":"uuid"},"kind":{"type":"string","enum":["BROWSE","MKDIR","PROVISION","BIND_AGENT","CREATE_FOLDER_PROJECT"]},"rootId":{"anyOf":[{"type":"string"},{"type":"null"}]},"relativePath":{"anyOf":[{"type":"string"},{"type":"null"}]},"newFolderName":{"anyOf":[{"type":"string"},{"type":"null"}]},"projectName":{"anyOf":[{"type":"string"},{"type":"null"}]},"agentId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"workspaceCopyId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"sessionId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"status":{"$ref":"#/$defs/ProjectOperationStatus"},"stage":{"anyOf":[{"type":"string"},{"type":"null"}]},"errorCode":{"anyOf":[{"type":"string"},{"type":"null"}]},"message":{"anyOf":[{"type":"string"},{"type":"null"}]},"folders":{"anyOf":[{"$ref":"#/$defs/ProjectFolderListing"},{"type":"null"}]},"folder":{"anyOf":[{"$ref":"#/$defs/ProjectFolderCreated"},{"type":"null"}]},"updatedAt":{"type":"string","format":"date-time"}},"required":["operationId","kind","status","updatedAt"]},"ImportOperationView":{"type":"object","additionalProperties":false,"required":["operationId","projectId","sourceUrl","stage","targetDirectory"],"properties":{"operationId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"sourceUrl":{"type":"string","minLength":1},"branch":{"type":["string","null"]},"stage":{"type":"string","enum":["REQUESTED","CLONING","CLONED","REGISTERED","FAILED"]},"failureCode":{"type":["string","null"]},"failureDetail":{"type":["string","null"]},"conversationId":{"type":["string","null"],"format":"uuid"},"targetDirectory":{"type":"string","minLength":1},"requestedName":{"type":["string","null"]},"requestedProviderId":{"type":["string","null"]}}},"ImportRetryRequest":{"type":"object","additionalProperties":false,"properties":{"providerId":{"type":"string","minLength":1},"name":{"type":"string","minLength":1}}},"ImportProjectRequest":{"type":"object","additionalProperties":false,"required":["url","providerId"],"properties":{"url":{"type":"string","minLength":1},"branch":{"type":"string"},"name":{"type":"string","minLength":1},"providerId":{"type":"string"}}},"WrappedDecisionAnswer":{"type":"object","additionalProperties":false,"required":["answer"],"properties":{"answer":{"$ref":"#/$defs/DecisionAnswerValue","description":"One complete answer. A permission request takes {\"optionId\":\"<offered option id>\"}; a form takes {\"answers\":{\"<questionId>\":{\"optionId\":\"<offered option id>\"} or {\"text\":\"<free text>\"}}} with every question answered exactly once. A bare string is refused. Null is refused as well: an absent answer is not an empty one."}}},"DecisionAnswerRequest":{"description":"One complete answer for one question. The documented body is {\"answer\": ...}; the naked form below is kept for older clients and is deprecated-compat — the controller reads `answer` when the body has that property and otherwise treats the whole body as the answer. Both branches are the same two shapes (permission or form), so a naked body is never interpreted as anything new.","oneOf":[{"$ref":"#/$defs/WrappedDecisionAnswer"},{"$ref":"#/$defs/DecisionAnswerValue"}]},"DecisionAnswer":{"type":"object","required":["decisionId","state","deliveredNow","answer"],"properties":{"decisionId":{"type":"string","format":"uuid"},"state":{"type":"string"},"deliveredNow":{"type":"boolean"},"answer":{"$ref":"#/$defs/StoredDecisionAnswer","description":"The stored answer — the normalized shape written to the process, not the request shape — or null when this delivery was recorded as expired."}}},"SetupStatus":{"type":"object","additionalProperties":false,"required":["initialized"],"properties":{"initialized":{"type":"boolean"}}},"SetupAuthorizeRequest":{"type":"object","additionalProperties":false,"required":["code"],"properties":{"code":{"type":"string","pattern":"^[A-Za-z0-9_-]{43}$","minLength":43,"maxLength":43}}},"SetupSession":{"type":"object","additionalProperties":false,"required":["authorized","csrfToken","expiresAt"],"properties":{"authorized":{"type":"boolean","enum":[true]},"csrfToken":{"type":"string","minLength":1},"expiresAt":{"type":"string","format":"date-time"}}},"SetupEnrollment":{"type":"object","additionalProperties":false,"required":["secret","otpauthUri","expiresAt"],"properties":{"secret":{"type":"string","pattern":"^[A-Z2-7]{32}$"},"otpauthUri":{"type":"string","maxLength":512},"expiresAt":{"type":"string","format":"date-time"}}},"SetupCompleteRequest":{"type":"object","additionalProperties":false,"required":["password","passwordConfirmation","totp"],"properties":{"password":{"type":"string","minLength":12,"maxLength":1024},"passwordConfirmation":{"type":"string","minLength":12,"maxLength":1024},"totp":{"type":"string","pattern":"^[0-9]{6}$","minLength":6,"maxLength":6}}},"SetupResult":{"type":"object","additionalProperties":false,"required":["actorId","recoveryCodes","expiresAt"],"properties":{"actorId":{"type":"string","format":"uuid"},"recoveryCodes":{"type":"array","minItems":10,"maxItems":10,"items":{"type":"string","pattern":"^[A-Za-z0-9_-]{43}$"}},"expiresAt":{"type":"string","format":"date-time"}}},"SetupAcknowledgeRequest":{"type":"object","additionalProperties":false,"required":["saved"],"properties":{"saved":{"type":"boolean","enum":[true]}}},"Id":{"type":"string","format":"uuid"},"Seq":{"type":"string","pattern":"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$","description":"Canonical non-negative decimal, 0 through 9223372036854775807; never a JSON number."},"Digest":{"type":"string","pattern":"^sha256:[0-9a-f]{64}$"},"AllowedAction":{"type":"object","properties":{"action":{"type":"string","enum":["POST_MESSAGE","PAUSE_DISPATCH","RESUME_DISPATCH","CANCEL_WORKFLOW","ANSWER_QUESTION","READ_CANDIDATE","ANSWER_NATIVE_DECISION","ACCEPT_TASK","REPORT_RESULT","REPORT_REVIEW","ASSIGN_QA","REQUEST_REWORK","TAKE_OVER","RETURN_CONTROL"]},"enabled":{"type":"boolean"},"reasonCode":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"expectedEntityRevision":{"$ref":"#/$defs/Seq"}},"required":["action","enabled","reasonCode","expectedEntityRevision"],"additionalProperties":true,"allOf":[{"if":{"properties":{"enabled":{"const":false}},"required":["enabled"]},"then":{"properties":{"reasonCode":{"type":"string","minLength":1,"maxLength":4096}}},"else":{"properties":{"reasonCode":{"type":"null"}}}}]},"Blocker":{"type":"object","properties":{"kind":{"type":"string","minLength":1,"maxLength":4096},"owner":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"scope":{"type":"string","minLength":1,"maxLength":4096},"reference":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]}},"required":["kind","owner","scope","reference"],"additionalProperties":true},"Workflow":{"type":"object","properties":{"workflowId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"lifecycle":{"type":"string","enum":["DRAFT","READY","ACTIVE","CANCELLING","ENDED"]},"outcome":{"anyOf":[{"type":"string","enum":["COMPLETED","FAILED","CANCELLED"]},{"type":"null"}]},"phase":{"type":"string","enum":["PREPARATION","PLANNING","EXECUTION","INTEGRATION","VALIDATION","DELIVERY"]},"displayStatus":{"type":"string","minLength":1,"maxLength":4096},"entityRevision":{"$ref":"#/$defs/Seq"},"dispatchPaused":{"type":"boolean"},"activeCount":{"type":"integer","minimum":0,"description":"Authoritative complete count for the entire workflow at the applied projection watermark, independent of page loading. Counts distinct attempts with native runs RUNNING/WAITING/STOPPING, plus started native runs not yet stop-confirmed even if terminal. Queued-only runs are excluded. If unavailable the server must not return a Workflow object with a fabricated zero; the client keeps the count locally unknown until it has the Workflow entity."},"recoveryState":{"type":"string","enum":["NONE","RECONCILING","MANUAL_REQUIRED"]},"blockers":{"type":"array","items":{"$ref":"#/$defs/Blocker"}},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}}},"required":["workflowId","projectId","hostId","lifecycle","outcome","phase","displayStatus","entityRevision","dispatchPaused","activeCount","recoveryState","blockers","allowedActions"],"additionalProperties":true,"allOf":[{"if":{"properties":{"lifecycle":{"const":"ENDED"}},"required":["lifecycle"]},"then":{"properties":{"outcome":{"type":"string","enum":["COMPLETED","FAILED","CANCELLED"]}}},"else":{"properties":{"outcome":{"type":"null"}}}}]},"Task":{"type":"object","properties":{"taskId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"lifecycle":{"type":"string","enum":["DRAFT","READY","ACTIVE","REVIEW_PENDING","CANCELLING","ENDED"]},"outcome":{"anyOf":[{"type":"string","enum":["ACCEPTED","FAILED","CANCELLED","SUPERSEDED"]},{"type":"null"}]},"entityRevision":{"$ref":"#/$defs/Seq"},"contractRevision":{"$ref":"#/$defs/Seq"},"currentAttemptId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"displayStatus":{"type":"string","minLength":1,"maxLength":4096},"blockers":{"type":"array","items":{"$ref":"#/$defs/Blocker"}},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}}},"required":["taskId","workflowId","lifecycle","outcome","entityRevision","contractRevision","currentAttemptId","displayStatus","blockers","allowedActions"],"additionalProperties":true,"allOf":[{"if":{"properties":{"lifecycle":{"const":"ENDED"}},"required":["lifecycle"]},"then":{"properties":{"outcome":{"type":"string","enum":["ACCEPTED","FAILED","CANCELLED","SUPERSEDED"]}}},"else":{"properties":{"outcome":{"type":"null"}}}}]},"Attempt":{"type":"object","properties":{"attemptId":{"type":"string","format":"uuid"},"taskId":{"type":"string","format":"uuid"},"lifecycle":{"type":"string","enum":["CREATED","ADMITTED","ACTIVE","STOPPING","ENDED"]},"outcome":{"anyOf":[{"type":"string","enum":["COMPLETED","FAILED","CANCELLED","INTERRUPTED","SUPERSEDED"]},{"type":"null"}]},"entityRevision":{"$ref":"#/$defs/Seq"},"bindingId":{"type":"string","format":"uuid"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"currentTurnId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"superseding":{"type":"boolean"},"resultId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"acceptanceReceipt":{"anyOf":[{"$ref":"#/$defs/AcceptanceReceipt"},{"type":"null"}]}},"required":["attemptId","taskId","lifecycle","outcome","entityRevision","bindingId","bindingGeneration","currentTurnId","superseding","resultId","acceptanceReceipt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"lifecycle":{"const":"ENDED"}},"required":["lifecycle"]},"then":{"properties":{"outcome":{"type":"string","enum":["COMPLETED","FAILED","CANCELLED","INTERRUPTED","SUPERSEDED"]}}},"else":{"properties":{"outcome":{"type":"null"}}}}]},"Turn":{"type":"object","properties":{"turnId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"runId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"turnPurpose":{"type":"string","enum":["RECEIVE","EXECUTE","RECEIVE_AND_EXECUTE"]},"entityRevision":{"$ref":"#/$defs/Seq"}},"required":["turnId","attemptId","runId","turnPurpose","entityRevision"],"additionalProperties":true},"Binding":{"type":"object","properties":{"bindingId":{"type":"string","format":"uuid"},"generation":{"$ref":"#/$defs/Seq"},"role":{"type":"string","enum":["COORDINATOR","DEVELOPER","QA","INTEGRATOR"]},"profileSnapshotId":{"type":"string","format":"uuid"},"conversationId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"workspaceId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"executionContextId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]}},"required":["bindingId","generation","role","profileSnapshotId","conversationId","workspaceId","executionContextId"],"additionalProperties":true},"AssignmentClaim":{"type":"object","properties":{"messageId":{"type":"string","format":"uuid"},"messageRevision":{"$ref":"#/$defs/Seq"},"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"contractRevision":{"$ref":"#/$defs/Seq"},"inputDigest":{"$ref":"#/$defs/Digest"},"bindingGeneration":{"$ref":"#/$defs/Seq"}},"required":["messageId","messageRevision","taskId","attemptId","contractRevision","inputDigest","bindingGeneration"],"additionalProperties":false},"ProfileFact":{"type":"object","properties":{"field":{"type":"string","minLength":1,"maxLength":4096},"requested":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"observed":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"applied":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"unknown":{"type":"boolean"},"evidenceRefs":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}}},"required":["field","requested","observed","applied","unknown","evidenceRefs"],"additionalProperties":true},"ProfileSnapshot":{"type":"object","properties":{"profileSnapshotId":{"type":"string","format":"uuid"},"harness":{"type":"string","minLength":1,"maxLength":4096},"harnessVersion":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"model":{"type":"string","minLength":1,"maxLength":4096},"acceptanceMode":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_TWO_TURN"],"description":"Frozen task-acceptance evidence mode: TOOL_ACK, BOUNDARY_MANIFEST, or RESTRICTED_TWO_TURN. RESTRICTED_TWO_TURN corresponds to receipt source RESTRICTED_RECEIVE_TURN. Independent of requestedMode."},"facts":{"type":"array","items":{"$ref":"#/$defs/ProfileFact"}},"capabilityEvidenceRefs":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}}},"required":["profileSnapshotId","harness","harnessVersion","model","acceptanceMode","facts","capabilityEvidenceRefs"],"additionalProperties":true,"description":"Frozen non-secret profile facts; qualification is separately evidenced."},"Workspace":{"type":"object","properties":{"workspaceId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"executionContextId":{"type":"string","format":"uuid"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"pathIdentityDigest":{"$ref":"#/$defs/Digest"},"repository":{"type":"string","minLength":1,"maxLength":4096},"canonicalPath":{"type":"string","minLength":1,"maxLength":4096},"actualCwd":{"type":"string","minLength":1,"maxLength":4096},"baseRevision":{"type":"string","minLength":1,"maxLength":4096},"inputDigest":{"$ref":"#/$defs/Digest"},"state":{"type":"string","enum":["REQUESTED","READY","OCCUPIED","STOP_UNCONFIRMED","RELEASED"]},"entityRevision":{"$ref":"#/$defs/Seq"}},"required":["workspaceId","hostId","attemptId","executionContextId","bindingGeneration","pathIdentityDigest","repository","canonicalPath","actualCwd","baseRevision","inputDigest","state","entityRevision"],"additionalProperties":true,"description":"Authorized readers only; inputDigest includes approved dirty and untracked input, not merely HEAD."},"AcceptanceReceipt":{"type":"object","properties":{"messageId":{"type":"string","format":"uuid"},"messageRevision":{"$ref":"#/$defs/Seq"},"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"contractRevision":{"$ref":"#/$defs/Seq"},"inputDigest":{"$ref":"#/$defs/Digest"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"receivedAt":{"type":"string","format":"date-time"},"source":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_RECEIVE_TURN"]}},"required":["messageId","messageRevision","taskId","attemptId","contractRevision","inputDigest","bindingGeneration","receivedAt","source"],"additionalProperties":true},"Delivery":{"type":"object","properties":{"queueItemId":{"type":"string","format":"uuid"},"logicalMessageId":{"type":"string","format":"uuid"},"messageId":{"type":"string","format":"uuid"},"messageRevision":{"$ref":"#/$defs/Seq"},"queueRevision":{"$ref":"#/$defs/Seq"},"mailboxSeq":{"$ref":"#/$defs/Seq"},"dispatchId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"queueState":{"type":"string","enum":["QUEUED","CLAIMED","SETTLED","WITHDRAWN","EXPIRED"]},"requestedMode":{"type":"string","enum":["NEXT_SAFE_BOUNDARY","STEER_PREFERRED","STEER_REQUIRED"],"description":"Requested delivery path policy: NEXT_SAFE_BOUNDARY, STEER_PREFERRED, or STEER_REQUIRED. This is not the acceptanceMode; actualPath and native/business evidence are separately observed."},"actualPath":{"anyOf":[{"type":"string","enum":["NEXT_TURN","STEER"]},{"type":"null"}]},"targetTurnId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"businessRejectionReason":{"type":"string","enum":["ARTIFACT_FILE_MISSING","MANIFEST_INCOMPLETE","ARTIFACT_BUDGET_EXCEEDED"],"description":"Host-observed cause of business rejection. Omitted when no supported cause was recorded."},"fallbackReason":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"nativeEvidence":{"anyOf":[{"type":"string","enum":["NATIVE_ACK","WRITTEN","REFUSED","UNKNOWN"]},{"type":"null"}]},"businessAcceptance":{"type":"string","enum":["PENDING","ACCEPTED","REJECTED"]},"acceptanceReceipt":{"anyOf":[{"$ref":"#/$defs/AcceptanceReceipt"},{"type":"null"}]},"acceptanceMode":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_TWO_TURN"],"description":"Frozen task-acceptance evidence mode: TOOL_ACK, BOUNDARY_MANIFEST, or RESTRICTED_TWO_TURN. RESTRICTED_TWO_TURN corresponds to receipt source RESTRICTED_RECEIVE_TURN. Independent of requestedMode."},"evidenceRef":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"observedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"dispatchPhase":{"type":"string","enum":["NOT_CLAIMED","CLAIMED","SEND_STARTED","EVIDENCE_RECORDED"]},"sendStartedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]}},"dependentSchemas":{"businessRejectionReason":{"properties":{"businessAcceptance":{"const":"REJECTED"}}}},"required":["queueItemId","logicalMessageId","messageId","messageRevision","queueRevision","mailboxSeq","dispatchId","queueState","requestedMode","actualPath","targetTurnId","fallbackReason","nativeEvidence","businessAcceptance","acceptanceReceipt","acceptanceMode","evidenceRef","observedAt","dispatchPhase","sendStartedAt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"}},"required":["businessAcceptance"]},"then":{"properties":{"acceptanceReceipt":{"$ref":"#/$defs/AcceptanceReceipt"},"dispatchPhase":{"enum":["SEND_STARTED","EVIDENCE_RECORDED"]},"dispatchId":{"type":"string","format":"uuid"}}},"else":{"properties":{"acceptanceReceipt":{"type":"null"}}}},{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"},"acceptanceMode":{"const":"TOOL_ACK"}},"required":["businessAcceptance","acceptanceMode"]},"then":{"properties":{"acceptanceReceipt":{"type":"object","properties":{"source":{"const":"TOOL_ACK"}},"required":["source"]}}}},{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"},"acceptanceMode":{"const":"BOUNDARY_MANIFEST"}},"required":["businessAcceptance","acceptanceMode"]},"then":{"properties":{"acceptanceReceipt":{"type":"object","properties":{"source":{"const":"BOUNDARY_MANIFEST"}},"required":["source"]}}}},{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"},"acceptanceMode":{"const":"RESTRICTED_TWO_TURN"}},"required":["businessAcceptance","acceptanceMode"]},"then":{"properties":{"acceptanceReceipt":{"type":"object","properties":{"source":{"const":"RESTRICTED_RECEIVE_TURN"}},"required":["source"]}}}},{"if":{"properties":{"dispatchPhase":{"enum":["NOT_CLAIMED","CLAIMED"]}},"required":["dispatchPhase"]},"then":{"properties":{"sendStartedAt":{"type":"null"},"nativeEvidence":{"type":"null"}}},"else":{"properties":{"sendStartedAt":{"type":"string","format":"date-time"}}}},{"if":{"properties":{"dispatchPhase":{"const":"SEND_STARTED"}},"required":["dispatchPhase"]},"then":{"properties":{"nativeEvidence":{"type":"null"}}}},{"if":{"properties":{"dispatchPhase":{"const":"EVIDENCE_RECORDED"}},"required":["dispatchPhase"]},"then":{"properties":{"nativeEvidence":{"type":"string","enum":["NATIVE_ACK","WRITTEN","REFUSED","UNKNOWN"]}}}}]},"Question":{"type":"object","properties":{"questionId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"entityRevision":{"$ref":"#/$defs/Seq"},"correlationId":{"type":"string","format":"uuid"},"status":{"type":"string","enum":["OPEN","ANSWER_SUBMITTED","ANSWER_APPLIED","RESOLVED"]},"owner":{"type":"string","minLength":1,"maxLength":4096},"proposedOwner":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"blockingTaskIds":{"type":"array","items":{"type":"string","format":"uuid"}},"contractRevision":{"$ref":"#/$defs/Seq"},"inputDigest":{"$ref":"#/$defs/Digest"},"prompt":{"type":"string","minLength":1,"maxLength":4096},"answerSubmittedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"answerAppliedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"resolvedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}}},"required":["questionId","workflowId","entityRevision","correlationId","status","owner","proposedOwner","blockingTaskIds","contractRevision","inputDigest","prompt","answerSubmittedAt","answerAppliedAt","resolvedAt","allowedActions"],"additionalProperties":true},"NativeDecision":{"type":"object","properties":{"decisionId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"runId":{"type":"string","format":"uuid"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"nativeRef":{},"status":{"type":"string","enum":["OPEN","CLAIMED","ANSWERED","EXPIRED","UNKNOWN"]},"hostSessionId":{"type":"string","format":"uuid","description":"Host internal sessions.session_id UUID, not provider DriverSession.nativeSessionId; provider native string is not exposed here."}},"required":["decisionId","hostId","runId","hostSessionId","bindingGeneration","nativeRef","status"],"additionalProperties":true,"description":"nativeRef retains JSON type; use decisionId via existing native answer endpoint, never a workflow Question id or stringified nativeRef."},"Candidate":{"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"executionContextId":{"type":"string","format":"uuid"},"manifestDigest":{"$ref":"#/$defs/Digest"},"sourceRevision":{"type":"string","minLength":1,"maxLength":4096},"environmentDigest":{"$ref":"#/$defs/Digest"},"complete":{"type":"boolean"}},"required":["resultId","candidateRevision","taskId","attemptId","executionContextId","manifestDigest","sourceRevision","environmentDigest","complete"],"additionalProperties":true},"ArtifactEntry":{"type":"object","properties":{"path":{"type":"string","minLength":1,"maxLength":4096},"digest":{"$ref":"#/$defs/Digest"},"sizeBytes":{"$ref":"#/$defs/Seq"},"kind":{"type":"string","enum":["FILE","LOG","PATCH","UNTRACKED_INPUT"]}},"required":["path","digest","sizeBytes","kind"],"additionalProperties":true},"ArtifactManifest":{"type":"object","properties":{"schemaVersion":{"const":1},"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"executionContextId":{"type":"string","format":"uuid"},"manifestDigest":{"$ref":"#/$defs/Digest"},"sourceRevision":{"type":"string","minLength":1,"maxLength":4096},"baseRevision":{"type":"string","minLength":1,"maxLength":4096},"inputDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"entries":{"type":"array","items":{"$ref":"#/$defs/ArtifactEntry"}},"complete":{"type":"boolean"},"createdAt":{"type":"string","format":"date-time"},"originKind":{"enum":["MANAGED_RUN","MANUAL_RETURN"]},"originatingRunId":{"type":"string","format":"uuid"}},"required":["schemaVersion","resultId","candidateRevision","executionContextId","manifestDigest","sourceRevision","baseRevision","inputDigest","environmentDigest","entries","complete","createdAt"],"additionalProperties":true,"dependentRequired":{"originKind":["originatingRunId"],"originatingRunId":["originKind"]},"description":"Immutable, authorized manifest; paths are relative, contained and normalized by Host; digest covers canonical manifest excluding manifestDigest."},"Check":{"type":"object","properties":{"checkId":{"type":"string","format":"uuid"},"name":{"type":"string","minLength":1,"maxLength":4096},"required":{"type":"boolean"},"status":{"type":"string","enum":["PASS","FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]},"evidenceRef":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"waiver":{"anyOf":[{"$ref":"#/$defs/Waiver"},{"type":"null"}]}},"required":["checkId","name","required","status","evidenceRef","waiver"],"additionalProperties":true},"Review":{"type":"object","properties":{"reviewTaskId":{"type":"string","format":"uuid"},"reviewAttemptId":{"type":"string","format":"uuid"},"reviewTargetTaskId":{"type":"string","format":"uuid"},"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"acceptanceDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"reviewerBindingId":{"type":"string","format":"uuid"},"checks":{"type":"array","items":{"$ref":"#/$defs/Check"}},"status":{"type":"string","enum":["PENDING","ACCEPTED","REJECTED","STALE"]},"acceptanceDisposition":{"anyOf":[{"type":"string","enum":["PASSED","WITH_EXCEPTIONS"]},{"type":"null"}]},"executionCloseout":{"type":"string","enum":["CONFIRMED","UNCONFIRMED"]},"candidateIntegrity":{"type":"string","enum":["VERIFIED","INVALID","UNKNOWN"]},"reviewerIdentity":{"type":"string","enum":["VERIFIED","INVALID","UNKNOWN"]}},"required":["reviewTaskId","reviewAttemptId","reviewTargetTaskId","resultId","candidateRevision","acceptanceDigest","environmentDigest","reviewerBindingId","checks","status","acceptanceDisposition","executionCloseout","candidateIntegrity","reviewerIdentity"],"additionalProperties":true,"allOf":[{"if":{"properties":{"status":{"const":"ACCEPTED"}},"required":["status"]},"then":{"properties":{"acceptanceDisposition":{"type":"string","enum":["PASSED","WITH_EXCEPTIONS"]},"executionCloseout":{"const":"CONFIRMED"},"candidateIntegrity":{"const":"VERIFIED"},"reviewerIdentity":{"const":"VERIFIED"},"checks":{"type":"array","minItems":1,"contains":{"type":"object","properties":{"required":{"const":true}},"required":["required"]}}}},"else":{"properties":{"acceptanceDisposition":{"type":"null"}}}},{"if":{"properties":{"acceptanceDisposition":{"const":"PASSED"}},"required":["acceptanceDisposition"]},"then":{"properties":{"checks":{"type":"array","items":{"not":{"type":"object","properties":{"required":{"const":true},"status":{"enum":["FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]}},"required":["required","status"]}}}}}},{"if":{"properties":{"acceptanceDisposition":{"const":"WITH_EXCEPTIONS"}},"required":["acceptanceDisposition"]},"then":{"properties":{"checks":{"type":"array","contains":{"type":"object","properties":{"required":{"const":true},"status":{"enum":["FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]}},"required":["required","status"]},"items":{"type":"object","if":{"type":"object","properties":{"required":{"const":true},"status":{"enum":["FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]}},"required":["required","status"]},"then":{"type":"object","properties":{"waiver":{"$ref":"#/$defs/Waiver"}}}}}}}}]},"Budget":{"type":"object","properties":{"goalLineageId":{"type":"string","format":"uuid"},"authorizationGrantId":{"type":"string","format":"uuid"},"budgetScopeId":{"type":"string","format":"uuid"},"defectLineageId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"maxCalls":{"type":"integer","minimum":0},"maxAttempts":{"type":"integer","minimum":0},"usedAttempts":{"type":"integer","minimum":0},"usedCalls":{"type":"integer","minimum":0},"reservedCalls":{"type":"integer","minimum":0},"maxWallSeconds":{"type":"integer","minimum":0},"maxTasks":{"type":"integer","minimum":0},"maxArtifactBytes":{"$ref":"#/$defs/Seq"},"maxContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"maxCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]},"knownCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]},"currency":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"automaticReworkUsed":{"type":"integer","minimum":0},"automaticReworkLimit":{"type":"integer","const":2},"usedWallSeconds":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"reservedWallSeconds":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"reservedAttempts":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"usedTasks":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"reservedTasks":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"usedArtifactBytes":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"reservedArtifactBytes":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"usedContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"reservedContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"reservedCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]}},"required":["goalLineageId","authorizationGrantId","budgetScopeId","defectLineageId","maxCalls","maxAttempts","usedAttempts","usedCalls","reservedCalls","maxWallSeconds","maxTasks","maxArtifactBytes","maxContextTokens","maxCost","knownCost","currency","automaticReworkUsed","automaticReworkLimit","usedWallSeconds","reservedWallSeconds","reservedAttempts","usedTasks","reservedTasks","usedArtifactBytes","reservedArtifactBytes","usedContextTokens","reservedContextTokens","reservedCost"],"additionalProperties":true,"description":"Unknown monetary amount is null, not zero; amounts use decimal text, never binary floating point."},"Capability":{"type":"object","properties":{"name":{"type":"string","minLength":1,"maxLength":4096},"featureEnabled":{"type":"boolean"},"qualification":{"type":"string","enum":["VERIFIED","UNVERIFIED","FAILED","NOT_APPLICABLE"]},"available":{"type":"boolean"},"reasonCodes":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}},"evidenceRefs":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}}},"required":["name","featureEnabled","qualification","available","reasonCodes","evidenceRefs"],"additionalProperties":true,"allOf":[{"if":{"properties":{"available":{"const":true}},"required":["available"]},"then":{"properties":{"featureEnabled":{"const":true},"qualification":{"const":"VERIFIED"}}}}]},"Readiness":{"type":"object","properties":{"hostId":{"type":"string","format":"uuid"},"schemaVersion":{"const":1},"supportedProtocolVersions":{"type":"array","items":{"type":"integer","minimum":1},"minItems":1},"stage":{"type":"string","enum":["M0","M1","M2","M3","M4"]},"capabilities":{"type":"array","items":{"$ref":"#/$defs/Capability"}},"observedAt":{"type":"string","format":"date-time"}},"required":["hostId","schemaVersion","supportedProtocolVersions","stage","capabilities","observedAt"],"additionalProperties":true},"InitialAuthorization":{"type":"object","properties":{"goalLineageId":{"type":"string","format":"uuid"},"authorizationGrantId":{"type":"string","format":"uuid"},"budgetScopeId":{"type":"string","format":"uuid"},"approvedScope":{"type":"string","minLength":1,"maxLength":4096},"maxCalls":{"type":"integer","minimum":0},"maxAttempts":{"type":"integer","minimum":0},"maxWallSeconds":{"type":"integer","minimum":0},"maxTasks":{"type":"integer","minimum":0},"maxArtifactBytes":{"$ref":"#/$defs/Seq"},"maxContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"maxCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]},"currency":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]}},"required":["goalLineageId","authorizationGrantId","budgetScopeId","approvedScope","maxCalls","maxAttempts","maxWallSeconds","maxTasks","maxArtifactBytes","maxContextTokens","maxCost","currency"],"additionalProperties":false},"CreateWorkflowPayload":{"type":"object","properties":{"projectId":{"type":"string","format":"uuid"},"title":{"type":"string","minLength":1,"maxLength":4096},"authorization":{"$ref":"#/$defs/InitialAuthorization"}},"required":["projectId","title","authorization"],"additionalProperties":false},"PostMessagePayload":{"type":"object","properties":{"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"text":{"type":"string","minLength":1,"maxLength":4096},"expectedContractRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"requestedMode":{"type":"string","enum":["NEXT_SAFE_BOUNDARY","STEER_PREFERRED","STEER_REQUIRED"],"description":"Requested delivery path policy: NEXT_SAFE_BOUNDARY, STEER_PREFERRED, or STEER_REQUIRED. This is not the acceptanceMode; actualPath and native/business evidence are separately observed."}},"required":["taskId","attemptId","text","expectedContractRevision","expectedBindingGeneration","requestedMode"],"additionalProperties":false},"AnswerQuestionPayload":{"type":"object","properties":{"questionId":{"type":"string","format":"uuid"},"expectedQuestionRevision":{"$ref":"#/$defs/Seq"},"answer":{"type":"string","minLength":1,"maxLength":4096}},"required":["questionId","expectedQuestionRevision","answer"],"additionalProperties":false},"ControlPayload":{"type":"object","properties":{"reason":{"type":"string","minLength":1,"maxLength":4096}},"required":["reason"],"additionalProperties":false},"AcceptTaskPayload":{"type":"object","properties":{"reportId":{"type":"string","format":"uuid"},"expectedTaskRevision":{"$ref":"#/$defs/Seq"},"expectedAttemptRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"acceptedAssignment":{"$ref":"#/$defs/AssignmentClaim"}},"required":["reportId","expectedTaskRevision","expectedAttemptRevision","expectedBindingGeneration","acceptedAssignment"],"additionalProperties":false},"ReportResultPayload":{"type":"object","properties":{"reportId":{"type":"string","format":"uuid"},"expectedTaskRevision":{"$ref":"#/$defs/Seq"},"expectedAttemptRevision":{"$ref":"#/$defs/Seq"},"expectedContractRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"candidate":{"$ref":"#/$defs/Candidate"},"acceptedAssignment":{"anyOf":[{"$ref":"#/$defs/AssignmentClaim"},{"type":"null"}]}},"required":["reportId","expectedTaskRevision","expectedAttemptRevision","expectedContractRevision","expectedBindingGeneration","candidate","acceptedAssignment"],"additionalProperties":false},"ReportReviewPayload":{"type":"object","properties":{"reportId":{"type":"string","format":"uuid"},"expectedReviewTaskRevision":{"$ref":"#/$defs/Seq"},"expectedReviewAttemptRevision":{"$ref":"#/$defs/Seq"},"expectedTargetTaskRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"review":{"$ref":"#/$defs/Review"}},"required":["reportId","expectedReviewTaskRevision","expectedReviewAttemptRevision","expectedTargetTaskRevision","expectedBindingGeneration","review"],"additionalProperties":false,"allOf":[{"type":"object","properties":{"review":{"type":"object","properties":{"status":{"const":"PENDING"},"acceptanceDisposition":{"type":"null"},"executionCloseout":{"const":"UNCONFIRMED"},"candidateIntegrity":{"const":"UNKNOWN"},"reviewerIdentity":{"const":"UNKNOWN"}},"required":["status","acceptanceDisposition","executionCloseout","candidateIntegrity","reviewerIdentity"]}}}],"description":"Untrusted reporter submits PENDING facts only; Host independently computes closeout, candidate integrity, reviewer identity, waiver authority and accepted disposition before publishing a final Review."},"AcceptanceRequirementInput":{"type":"object","properties":{"key":{"type":"string","minLength":1,"maxLength":200,"pattern":"\\S","description":"Stable requirement key, 1..200 characters and non-blank. Keys must be unique within acceptanceRequirements; that cross-item rule is enforced by the request parser and the requirement-set record, not by this schema."},"text":{"type":"string","minLength":1,"maxLength":4096,"pattern":"\\S","description":"The requirement text exactly as submitted, 1..4096 characters and non-blank. Registering it is a requirement input, never a QA pass and never business acceptance."}},"required":["key","text"],"additionalProperties":false,"description":"One explicitly supplied acceptance requirement. Only key and text are accepted; any other member is a 400 INVALID_REQUEST."},"PrepareAndActivateWorkflowPayload":{"type":"object","properties":{"profileId":{"type":"string","format":"uuid","description":"Existing immutable wf_profile_snapshot.profile_id that belongs to exactly this workflow; never a host-global profile id and never an id this command creates."},"workspaceId":{"type":"string","format":"uuid","description":"Stable id of the physically prepared workspace record bound to this workflow, host and project; never a workspace_copies id and never a client supplied path."},"acceptanceMode":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_TWO_TURN"],"description":"Frozen acceptance-evidence mode for the first task. All three public modes stay legal; this slice accepts only BOUNDARY_MANIFEST and the value must equal the selected profile mode, otherwise 409 CAPABILITY_UNVERIFIED."},"acceptanceRequirements":{"type":"array","minItems":1,"maxItems":64,"items":{"$ref":"#/$defs/AcceptanceRequirementInput"},"description":"Ordered 1..64 explicitly supplied requirement entries registered as the current acceptance requirements in this transaction; order and full text are preserved and the keys must be unique across the array."},"taskTitle":{"type":"string","minLength":1,"maxLength":200,"pattern":"\\S","description":"Contract title of the first task, 1..200 characters and non-blank. It is stored in the task-contract snapshot, not in a wf_task title column."},"reason":{"type":"string","minLength":1,"maxLength":200,"pattern":"\\S","description":"Optional audit reason, 1..200 characters and non-blank when present. Omitting it stays omitted in the canonical command digest; an explicit null is a 400, not an omission."}},"required":["profileId","workspaceId","acceptanceMode","acceptanceRequirements","taskTitle"],"additionalProperties":false,"description":"Prepare-and-activate payload: select the qualified profile and the prepared workspace, register the current acceptance requirements and the first task title. Client supplied task, attempt, binding, actor, run, source, reservation, host, epoch, qualification and approval fields are not part of this contract and are rejected as unknown members."},"CreateWorkflowCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"CREATE_WORKFLOW"},"payload":{"$ref":"#/$defs/CreateWorkflowPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"PostMessageCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"POST_MESSAGE"},"payload":{"$ref":"#/$defs/PostMessagePayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"AnswerQuestionCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"ANSWER_QUESTION"},"payload":{"$ref":"#/$defs/AnswerQuestionPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"PauseDispatchCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"PAUSE_DISPATCH"},"payload":{"$ref":"#/$defs/ControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"ResumeDispatchCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"RESUME_DISPATCH"},"payload":{"$ref":"#/$defs/ControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"CancelWorkflowCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"CANCEL_WORKFLOW"},"payload":{"$ref":"#/$defs/ControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"AcceptTaskCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"ACCEPT_TASK"},"payload":{"$ref":"#/$defs/AcceptTaskPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"ReportResultCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"REPORT_RESULT"},"payload":{"oneOf":[{"$ref":"#/$defs/ReportResultPayload"},{"$ref":"#/$defs/ManagedResultPayload"}]}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"ReportReviewCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"REPORT_REVIEW"},"payload":{"$ref":"#/$defs/ReportReviewPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"PrepareAndActivateWorkflowCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"PREPARE_AND_ACTIVATE_WORKFLOW"},"payload":{"$ref":"#/$defs/PrepareAndActivateWorkflowPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"ManagedResultPayload":{"type":"object","properties":{"resultId":{"type":"string","format":"uuid"}},"required":["resultId"],"additionalProperties":false},"CandidateControlPayload":{"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"}},"required":["resultId","candidateRevision"],"additionalProperties":false},"AssignQaPayload":{"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"credentialDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"expiresAt":{"type":"string","format":"date-time"}},"required":["resultId","candidateRevision","credentialDigest","environmentDigest","expiresAt"],"additionalProperties":false},"AssignQaCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"ASSIGN_QA"},"payload":{"$ref":"#/$defs/AssignQaPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"RequestReworkCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"REQUEST_REWORK"},"payload":{"$ref":"#/$defs/CandidateControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"TakeOverCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"TAKE_OVER"},"payload":{"$ref":"#/$defs/CandidateControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"ReturnControlCommand":{"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"RETURN_CONTROL"},"payload":{"$ref":"#/$defs/CandidateControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false},"Command":{"oneOf":[{"$ref":"#/$defs/CreateWorkflowCommand"},{"$ref":"#/$defs/PostMessageCommand"},{"$ref":"#/$defs/AnswerQuestionCommand"},{"$ref":"#/$defs/PauseDispatchCommand"},{"$ref":"#/$defs/ResumeDispatchCommand"},{"$ref":"#/$defs/CancelWorkflowCommand"},{"$ref":"#/$defs/AcceptTaskCommand"},{"$ref":"#/$defs/ReportResultCommand"},{"$ref":"#/$defs/ReportReviewCommand"},{"$ref":"#/$defs/PrepareAndActivateWorkflowCommand"},{"$ref":"#/$defs/AssignQaCommand"},{"$ref":"#/$defs/RequestReworkCommand"},{"$ref":"#/$defs/TakeOverCommand"},{"$ref":"#/$defs/ReturnControlCommand"}]},"WorkflowCommandReceipt":{"type":"object","properties":{"schemaVersion":{"const":1},"hostId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"commandId":{"type":"string","format":"uuid"},"commandType":{"type":"string","enum":["CREATE_WORKFLOW","POST_MESSAGE","ANSWER_QUESTION","PAUSE_DISPATCH","RESUME_DISPATCH","CANCEL_WORKFLOW","ACCEPT_TASK","REPORT_RESULT","REPORT_REVIEW","PREPARE_AND_ACTIVATE_WORKFLOW","ASSIGN_QA","REQUEST_REWORK","TAKE_OVER","RETURN_CONTROL"]},"payloadDigest":{"$ref":"#/$defs/Digest"},"status":{"const":"PERSISTED"},"persistedAt":{"type":"string","format":"date-time"},"entityRevision":{"$ref":"#/$defs/Seq"},"workflowSeq":{"$ref":"#/$defs/Seq"},"messageId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"queueItemId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"receiptUrl":{"type":"string","minLength":1,"maxLength":4096},"successorWorkflowId":{"type":"string","format":"uuid","description":"Qualified successor Workflow whose managed repair has been queued under the same goal and budget."}},"required":["schemaVersion","hostId","projectId","workflowId","commandId","commandType","payloadDigest","status","persistedAt","entityRevision","workflowSeq","messageId","queueItemId","receiptUrl"],"additionalProperties":true,"dependentSchemas":{"successorWorkflowId":{"properties":{"commandType":{"const":"REQUEST_REWORK"},"messageId":{"type":"string","format":"uuid"},"queueItemId":{"type":"string","format":"uuid"}}}},"description":"The only positive command-acceptance evidence here is a valid authenticated Host receipt with matching command key and payload. A 202 with a missing, corrupt or mismatched body is unknown."},"CurrentFacts":{"type":"object","properties":{"entityKind":{"type":"string","minLength":1,"maxLength":4096},"entityId":{"type":"string","format":"uuid"},"state":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"entityRevision":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"bindingGeneration":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]}},"required":["entityKind","entityId","state","entityRevision","bindingGeneration"],"additionalProperties":true},"ProjectWorkflowListItem":{"type":"object","properties":{"workflowId":{"type":"string","format":"uuid"},"title":{"type":["string","null"]},"lifecycle":{"type":"string","enum":["DRAFT","READY","ACTIVE","CANCELLING","ENDED"]},"pinned":{"type":"boolean"},"createdAt":{"type":"string","format":"date-time"},"deletedAt":{"type":["string","null"],"format":"date-time"}},"required":["workflowId","title","lifecycle","pinned","createdAt"]},"ProjectWorkflowList":{"type":"object","properties":{"items":{"type":"array","items":{"$ref":"#/$defs/ProjectWorkflowListItem"}}},"required":["items"]},"ProjectWorkflowPin":{"type":"object","properties":{"pinned":{"type":"boolean"}},"required":["pinned"],"additionalProperties":false},"WorkflowError":{"type":"object","properties":{"schemaVersion":{"const":1},"code":{"type":"string","enum":["INVALID_REQUEST","ATTACHMENT_LIMIT_EXCEEDED","DIRECTORY_NOT_FOUND","DIRECTORY_NOT_A_DIRECTORY","EXECUTION_CONFIG_REQUIRED","EXECUTION_MODEL_UNAVAILABLE","EXECUTION_MODE_NOT_DECLARED","EXECUTION_ADMISSION_BLOCKED","DIRECTORY_OUTSIDE_ROOT","DIRECTORY_UNREADABLE","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND","IDEMPOTENCY_CONFLICT","STATE_CONFLICT","ATTACHMENT_NOT_READY","STALE_RUNTIME_EPOCH","CURSOR_EXPIRED","ARTIFACT_EXPIRED","INSPECTION_EXPIRED","GONE","PAYLOAD_TOO_LARGE","MEDIA_TYPE_UNSUPPORTED","RATE_LIMITED","RUNTIME_UNAVAILABLE"]},"reasonCode":{"anyOf":[{"type":"string","enum":["INVALID_REQUEST","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND","COMMAND_KEY_CONFLICT","VERSION_CONFLICT","STALE_BINDING","STALE_CONTRACT","STATE_CONFLICT","DELIVERY_UNKNOWN","STOP_UNCONFIRMED","CAPABILITY_UNVERIFIED","QUEUE_FULL","CURSOR_EXPIRED","CANDIDATE_EXPIRED","PAGE_ENTITY_TOO_LARGE","STORAGE_UNAVAILABLE"]},{"type":"string","minLength":1,"maxLength":4096,"not":{"enum":["INVALID_REQUEST","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND","COMMAND_KEY_CONFLICT","VERSION_CONFLICT","STALE_BINDING","STALE_CONTRACT","STATE_CONFLICT","DELIVERY_UNKNOWN","STOP_UNCONFIRMED","CAPABILITY_UNVERIFIED","QUEUE_FULL","CURSOR_EXPIRED","CANDIDATE_EXPIRED","PAGE_ENTITY_TOO_LARGE","STORAGE_UNAVAILABLE"]}}],"description":"Stable extensible registry: see REASON-CODES.md. Unknown values must be displayed safely without automatic action or inferred command outcome."},"message":{"type":"string","minLength":1,"maxLength":4096},"currentEntityRevision":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"currentFacts":{"anyOf":[{"$ref":"#/$defs/CurrentFacts"},{"type":"null"}]},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}},"receiptUrl":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"retryable":{"type":"boolean"},"requestId":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"runId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]}},"required":["schemaVersion","code","reasonCode","message","currentEntityRevision","currentFacts","allowedActions","receiptUrl","retryable","requestId"],"additionalProperties":true,"description":"A typed error is diagnostic and is not by itself proof that a command was not committed. Non-2xx, transport errors and unreadable or empty 2xx leave command acceptance unknown; query/replay the original key. retryable is not commit evidence."},"SnapshotEntity":{"oneOf":[{"type":"object","properties":{"kind":{"const":"WORKFLOW"},"value":{"$ref":"#/$defs/Workflow"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"TASK"},"value":{"$ref":"#/$defs/Task"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"ATTEMPT"},"value":{"$ref":"#/$defs/Attempt"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"TURN"},"value":{"$ref":"#/$defs/Turn"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"BINDING"},"value":{"$ref":"#/$defs/Binding"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"PROFILE"},"value":{"$ref":"#/$defs/ProfileSnapshot"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"WORKSPACE"},"value":{"$ref":"#/$defs/Workspace"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"DELIVERY"},"value":{"$ref":"#/$defs/Delivery"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"QUESTION"},"value":{"$ref":"#/$defs/Question"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"NATIVE_DECISION"},"value":{"$ref":"#/$defs/NativeDecision"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"CANDIDATE"},"value":{"$ref":"#/$defs/Candidate"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"REVIEW"},"value":{"$ref":"#/$defs/Review"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"BUDGET"},"value":{"$ref":"#/$defs/Budget"}},"required":["kind","value"],"additionalProperties":true}]},"SnapshotPage":{"type":"object","properties":{"schemaVersion":{"const":1},"hostId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"snapshotId":{"type":"string","format":"uuid"},"appliedWorkflowSeq":{"$ref":"#/$defs/Seq"},"coverage":{"type":"array","items":{"type":"string","enum":["WORKFLOW","TASK","ATTEMPT","TURN","BINDING","PROFILE","WORKSPACE","DELIVERY","QUESTION","NATIVE_DECISION","CANDIDATE","REVIEW","BUDGET"]},"minItems":1,"uniqueItems":true},"items":{"type":"array","items":{"$ref":"#/$defs/SnapshotEntity"},"maxItems":100},"complete":{"type":"boolean"},"nextCursor":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"expiresAt":{"type":"string","format":"date-time"}},"required":["schemaVersion","hostId","workflowId","snapshotId","appliedWorkflowSeq","coverage","items","complete","nextCursor","expiresAt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"complete":{"const":true}},"required":["complete"]},"then":{"properties":{"nextCursor":{"type":"null"}}},"else":{"properties":{"nextCursor":{"type":"string","minLength":1,"maxLength":4096}}}}],"description":"Maximum serialized UTF-8 response page size 262144 bytes and 100 items; reject an oversized entity."},"WorkflowEvent":{"type":"object","properties":{"schemaVersion":{"const":1},"eventId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"workflowSeq":{"$ref":"#/$defs/Seq"},"causationId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"occurredAt":{"type":"string","format":"date-time"},"type":{"const":"ENTITY_UPSERTED"},"entity":{"$ref":"#/$defs/SnapshotEntity"}},"required":["schemaVersion","eventId","hostId","workflowId","workflowSeq","causationId","occurredAt","type","entity"],"additionalProperties":true,"description":"Complete entity replacement within this workflow; unknown version/type must not be silently applied."},"EventPage":{"type":"object","properties":{"schemaVersion":{"const":1},"hostId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"afterSeq":{"$ref":"#/$defs/Seq"},"events":{"type":"array","items":{"$ref":"#/$defs/WorkflowEvent"},"maxItems":100},"nextCursor":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"complete":{"type":"boolean"},"expiresAt":{"type":"string","format":"date-time"}},"required":["schemaVersion","hostId","workflowId","afterSeq","events","nextCursor","complete","expiresAt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"complete":{"const":true}},"required":["complete"]},"then":{"properties":{"nextCursor":{"type":"null"}}},"else":{"properties":{"nextCursor":{"type":"string","minLength":1,"maxLength":4096}}}}],"description":"Maximum serialized UTF-8 response page size 262144 bytes and 100 items; reject an oversized entity."},"WorkflowQaAssignment":{"type":"object","properties":{"schemaVersion":{"const":1},"projectId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"manifestDigest":{"$ref":"#/$defs/Digest"},"acceptanceDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"reviewTaskId":{"type":"string","format":"uuid"},"reviewAttemptId":{"type":"string","format":"uuid"},"reviewTargetTaskId":{"type":"string","format":"uuid"},"reviewerBindingId":{"type":"string","format":"uuid"},"reviewTaskRevision":{"$ref":"#/$defs/Seq"},"reviewAttemptRevision":{"$ref":"#/$defs/Seq"},"targetTaskRevision":{"$ref":"#/$defs/Seq"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"workflowRevision":{"$ref":"#/$defs/Seq"},"status":{"enum":["ASSIGNED","CLAIMED","REJECTED","DELIVERED","STALE"]},"expiresAt":{"type":"string","format":"date-time"},"checks":{"type":"array","items":{"$ref":"#/$defs/Check"}},"acceptedAssignment":{"$ref":"#/$defs/AssignmentClaim"},"review":{"anyOf":[{"$ref":"#/$defs/Review"},{"type":"null"}]}},"required":["schemaVersion","projectId","workflowId","resultId","candidateRevision","manifestDigest","acceptanceDigest","environmentDigest","reviewTaskId","reviewAttemptId","reviewTargetTaskId","reviewerBindingId","reviewTaskRevision","reviewAttemptRevision","targetTaskRevision","bindingGeneration","workflowRevision","status","expiresAt","checks","acceptedAssignment","review"],"additionalProperties":false},"CandidateDiff":{"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"manifestDigest":{"$ref":"#/$defs/Digest"},"content":{"type":"string","maxLength":262144},"truncated":{"type":"boolean"},"binaryPaths":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}},"expiresAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]}},"required":["resultId","candidateRevision","manifestDigest","content","truncated","binaryPaths","expiresAt"],"additionalProperties":true},"EventsQuery":{"type":"object","properties":{"afterSeq":{"$ref":"#/$defs/Seq"},"cursor":{"type":"string","minLength":1,"maxLength":4096},"limit":{"type":"integer","minimum":1,"maximum":100}},"required":[],"additionalProperties":false,"oneOf":[{"type":"object","properties":{"afterSeq":{}},"required":["afterSeq"]},{"type":"object","properties":{"cursor":{}},"required":["cursor"]}]},"Waiver":{"type":"object","properties":{"waiverId":{"type":"string","format":"uuid"},"originalCheckId":{"type":"string","format":"uuid"},"reason":{"type":"string","minLength":1,"maxLength":4096},"scope":{"type":"string","minLength":1,"maxLength":4096},"approvedBy":{"type":"string","minLength":1,"maxLength":4096},"approvedAt":{"type":"string","format":"date-time"}},"required":["waiverId","originalCheckId","reason","scope","approvedBy","approvedAt"],"additionalProperties":true}},"oneOf":[{"type":"object","required":["name","value"],"properties":{"name":{"const":"WorkflowCommandReceipt"},"value":{"$ref":"#/$defs/WorkflowCommandReceipt"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"SnapshotPage"},"value":{"$ref":"#/$defs/SnapshotPage"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"EventPage"},"value":{"$ref":"#/$defs/EventPage"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"WorkflowEvent"},"value":{"$ref":"#/$defs/WorkflowEvent"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"SnapshotEntity"},"value":{"$ref":"#/$defs/SnapshotEntity"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"WorkflowError"},"value":{"$ref":"#/$defs/WorkflowError"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"Command"},"value":{"$ref":"#/$defs/Command"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"NativeDecision"},"value":{"$ref":"#/$defs/NativeDecision"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"CatalogEntry"},"value":{"$ref":"#/$defs/CatalogEntry"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"ArtifactManifest"},"value":{"$ref":"#/$defs/ArtifactManifest"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"CandidateDiff"},"value":{"$ref":"#/$defs/CandidateDiff"}}},{"type":"object","required":["name","value"],"properties":{"name":{"const":"WorkflowQaAssignment"},"value":{"$ref":"#/$defs/WorkflowQaAssignment"}}}]};
const schema32 = {"type":"object","properties":{"schemaVersion":{"const":1},"hostId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"commandId":{"type":"string","format":"uuid"},"commandType":{"type":"string","enum":["CREATE_WORKFLOW","POST_MESSAGE","ANSWER_QUESTION","PAUSE_DISPATCH","RESUME_DISPATCH","CANCEL_WORKFLOW","ACCEPT_TASK","REPORT_RESULT","REPORT_REVIEW","PREPARE_AND_ACTIVATE_WORKFLOW","ASSIGN_QA","REQUEST_REWORK","TAKE_OVER","RETURN_CONTROL"]},"payloadDigest":{"$ref":"#/$defs/Digest"},"status":{"const":"PERSISTED"},"persistedAt":{"type":"string","format":"date-time"},"entityRevision":{"$ref":"#/$defs/Seq"},"workflowSeq":{"$ref":"#/$defs/Seq"},"messageId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"queueItemId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"receiptUrl":{"type":"string","minLength":1,"maxLength":4096},"successorWorkflowId":{"type":"string","format":"uuid","description":"Qualified successor Workflow whose managed repair has been queued under the same goal and budget."}},"required":["schemaVersion","hostId","projectId","workflowId","commandId","commandType","payloadDigest","status","persistedAt","entityRevision","workflowSeq","messageId","queueItemId","receiptUrl"],"additionalProperties":true,"dependentSchemas":{"successorWorkflowId":{"properties":{"commandType":{"const":"REQUEST_REWORK"},"messageId":{"type":"string","format":"uuid"},"queueItemId":{"type":"string","format":"uuid"}}}},"description":"The only positive command-acceptance evidence here is a valid authenticated Host receipt with matching command key and payload. A 202 with a missing, corrupt or mismatched body is unknown."};
const schema33 = {"type":"string","pattern":"^sha256:[0-9a-f]{64}$"};
const schema34 = {"type":"string","pattern":"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$","description":"Canonical non-negative decimal, 0 through 9223372036854775807; never a JSON number."};
const formats0 = /^(?:urn:uuid:)?[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const formats8 = ajvFormats.fullFormats["date-time"];
const pattern4 = new RegExp("^sha256:[0-9a-f]{64}$", "u");
const pattern5 = new RegExp("^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$", "u");
const func1 = ucs2length;

function validate21(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate21.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.hostId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostId"},message:"must have required property '"+"hostId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.projectId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "projectId"},message:"must have required property '"+"projectId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.workflowId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.commandId === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.commandType === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandType"},message:"must have required property '"+"commandType"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.payloadDigest === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payloadDigest"},message:"must have required property '"+"payloadDigest"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.status === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.persistedAt === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "persistedAt"},message:"must have required property '"+"persistedAt"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.entityRevision === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.workflowSeq === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowSeq"},message:"must have required property '"+"workflowSeq"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.messageId === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "messageId"},message:"must have required property '"+"messageId"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.queueItemId === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "queueItemId"},message:"must have required property '"+"queueItemId"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.receiptUrl === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "receiptUrl"},message:"must have required property '"+"receiptUrl"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err14 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.hostId !== undefined){
let data1 = data.hostId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err15 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.projectId !== undefined){
let data2 = data.projectId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err17 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.workflowId !== undefined){
let data3 = data.workflowId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err19 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.commandId !== undefined){
let data4 = data.commandId;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err21 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
else {
const err22 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.commandType !== undefined){
let data5 = data.commandType;
if(typeof data5 !== "string"){
const err23 = {instancePath:instancePath+"/commandType",schemaPath:"#/properties/commandType/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
if(!((((((((((((((data5 === "CREATE_WORKFLOW") || (data5 === "POST_MESSAGE")) || (data5 === "ANSWER_QUESTION")) || (data5 === "PAUSE_DISPATCH")) || (data5 === "RESUME_DISPATCH")) || (data5 === "CANCEL_WORKFLOW")) || (data5 === "ACCEPT_TASK")) || (data5 === "REPORT_RESULT")) || (data5 === "REPORT_REVIEW")) || (data5 === "PREPARE_AND_ACTIVATE_WORKFLOW")) || (data5 === "ASSIGN_QA")) || (data5 === "REQUEST_REWORK")) || (data5 === "TAKE_OVER")) || (data5 === "RETURN_CONTROL"))){
const err24 = {instancePath:instancePath+"/commandType",schemaPath:"#/properties/commandType/enum",keyword:"enum",params:{allowedValues: schema32.properties.commandType.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
if(data.payloadDigest !== undefined){
let data6 = data.payloadDigest;
if(typeof data6 === "string"){
if(!pattern4.test(data6)){
const err25 = {instancePath:instancePath+"/payloadDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
else {
const err26 = {instancePath:instancePath+"/payloadDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data.status !== undefined){
if("PERSISTED" !== data.status){
const err27 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/const",keyword:"const",params:{allowedValue: "PERSISTED"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
if(data.persistedAt !== undefined){
let data8 = data.persistedAt;
if(typeof data8 === "string"){
if(!(formats8.validate(data8))){
const err28 = {instancePath:instancePath+"/persistedAt",schemaPath:"#/properties/persistedAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
else {
const err29 = {instancePath:instancePath+"/persistedAt",schemaPath:"#/properties/persistedAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
if(data.entityRevision !== undefined){
let data9 = data.entityRevision;
if(typeof data9 === "string"){
if(!pattern5.test(data9)){
const err30 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
else {
const err31 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
if(data.workflowSeq !== undefined){
let data10 = data.workflowSeq;
if(typeof data10 === "string"){
if(!pattern5.test(data10)){
const err32 = {instancePath:instancePath+"/workflowSeq",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/workflowSeq",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
if(data.messageId !== undefined){
let data11 = data.messageId;
const _errs26 = errors;
let valid4 = false;
const _errs27 = errors;
if(typeof data11 === "string"){
if(!(formats0.test(data11))){
const err34 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
else {
const err35 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
var _valid0 = _errs27 === errors;
valid4 = valid4 || _valid0;
const _errs29 = errors;
if(data11 !== null){
const err36 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
var _valid0 = _errs29 === errors;
valid4 = valid4 || _valid0;
if(!valid4){
const err37 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
else {
errors = _errs26;
if(vErrors !== null){
if(_errs26){
vErrors.length = _errs26;
}
else {
vErrors = null;
}
}
}
}
if(data.queueItemId !== undefined){
let data12 = data.queueItemId;
const _errs32 = errors;
let valid5 = false;
const _errs33 = errors;
if(typeof data12 === "string"){
if(!(formats0.test(data12))){
const err38 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/properties/queueItemId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
else {
const err39 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/properties/queueItemId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
var _valid1 = _errs33 === errors;
valid5 = valid5 || _valid1;
const _errs35 = errors;
if(data12 !== null){
const err40 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/properties/queueItemId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
var _valid1 = _errs35 === errors;
valid5 = valid5 || _valid1;
if(!valid5){
const err41 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/properties/queueItemId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
else {
errors = _errs32;
if(vErrors !== null){
if(_errs32){
vErrors.length = _errs32;
}
else {
vErrors = null;
}
}
}
}
if(data.receiptUrl !== undefined){
let data13 = data.receiptUrl;
if(typeof data13 === "string"){
if(func1(data13) > 4096){
const err42 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
if(func1(data13) < 1){
const err43 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
}
else {
const err44 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
}
if(data.successorWorkflowId !== undefined){
let data14 = data.successorWorkflowId;
if(typeof data14 === "string"){
if(!(formats0.test(data14))){
const err45 = {instancePath:instancePath+"/successorWorkflowId",schemaPath:"#/properties/successorWorkflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
}
else {
const err46 = {instancePath:instancePath+"/successorWorkflowId",schemaPath:"#/properties/successorWorkflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
}
if(data.successorWorkflowId !== undefined){
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.commandType !== undefined){
if("REQUEST_REWORK" !== data.commandType){
const err47 = {instancePath:instancePath+"/commandType",schemaPath:"#/dependentSchemas/successorWorkflowId/properties/commandType/const",keyword:"const",params:{allowedValue: "REQUEST_REWORK"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
}
if(data.messageId !== undefined){
let data16 = data.messageId;
if(typeof data16 === "string"){
if(!(formats0.test(data16))){
const err48 = {instancePath:instancePath+"/messageId",schemaPath:"#/dependentSchemas/successorWorkflowId/properties/messageId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
}
else {
const err49 = {instancePath:instancePath+"/messageId",schemaPath:"#/dependentSchemas/successorWorkflowId/properties/messageId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
}
if(data.queueItemId !== undefined){
let data17 = data.queueItemId;
if(typeof data17 === "string"){
if(!(formats0.test(data17))){
const err50 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/dependentSchemas/successorWorkflowId/properties/queueItemId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
}
else {
const err51 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/dependentSchemas/successorWorkflowId/properties/queueItemId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
}
}
}
else {
const err52 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
validate21.errors = vErrors;
return errors === 0;
}
validate21.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema36 = {"type":"object","properties":{"schemaVersion":{"const":1},"hostId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"snapshotId":{"type":"string","format":"uuid"},"appliedWorkflowSeq":{"$ref":"#/$defs/Seq"},"coverage":{"type":"array","items":{"type":"string","enum":["WORKFLOW","TASK","ATTEMPT","TURN","BINDING","PROFILE","WORKSPACE","DELIVERY","QUESTION","NATIVE_DECISION","CANDIDATE","REVIEW","BUDGET"]},"minItems":1,"uniqueItems":true},"items":{"type":"array","items":{"$ref":"#/$defs/SnapshotEntity"},"maxItems":100},"complete":{"type":"boolean"},"nextCursor":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"expiresAt":{"type":"string","format":"date-time"}},"required":["schemaVersion","hostId","workflowId","snapshotId","appliedWorkflowSeq","coverage","items","complete","nextCursor","expiresAt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"complete":{"const":true}},"required":["complete"]},"then":{"properties":{"nextCursor":{"type":"null"}}},"else":{"properties":{"nextCursor":{"type":"string","minLength":1,"maxLength":4096}}}}],"description":"Maximum serialized UTF-8 response page size 262144 bytes and 100 items; reject an oversized entity."};
const schema38 = {"oneOf":[{"type":"object","properties":{"kind":{"const":"WORKFLOW"},"value":{"$ref":"#/$defs/Workflow"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"TASK"},"value":{"$ref":"#/$defs/Task"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"ATTEMPT"},"value":{"$ref":"#/$defs/Attempt"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"TURN"},"value":{"$ref":"#/$defs/Turn"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"BINDING"},"value":{"$ref":"#/$defs/Binding"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"PROFILE"},"value":{"$ref":"#/$defs/ProfileSnapshot"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"WORKSPACE"},"value":{"$ref":"#/$defs/Workspace"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"DELIVERY"},"value":{"$ref":"#/$defs/Delivery"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"QUESTION"},"value":{"$ref":"#/$defs/Question"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"NATIVE_DECISION"},"value":{"$ref":"#/$defs/NativeDecision"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"CANDIDATE"},"value":{"$ref":"#/$defs/Candidate"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"REVIEW"},"value":{"$ref":"#/$defs/Review"}},"required":["kind","value"],"additionalProperties":true},{"type":"object","properties":{"kind":{"const":"BUDGET"},"value":{"$ref":"#/$defs/Budget"}},"required":["kind","value"],"additionalProperties":true}]};
const schema39 = {"type":"object","properties":{"workflowId":{"type":"string","format":"uuid"},"projectId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"lifecycle":{"type":"string","enum":["DRAFT","READY","ACTIVE","CANCELLING","ENDED"]},"outcome":{"anyOf":[{"type":"string","enum":["COMPLETED","FAILED","CANCELLED"]},{"type":"null"}]},"phase":{"type":"string","enum":["PREPARATION","PLANNING","EXECUTION","INTEGRATION","VALIDATION","DELIVERY"]},"displayStatus":{"type":"string","minLength":1,"maxLength":4096},"entityRevision":{"$ref":"#/$defs/Seq"},"dispatchPaused":{"type":"boolean"},"activeCount":{"type":"integer","minimum":0,"description":"Authoritative complete count for the entire workflow at the applied projection watermark, independent of page loading. Counts distinct attempts with native runs RUNNING/WAITING/STOPPING, plus started native runs not yet stop-confirmed even if terminal. Queued-only runs are excluded. If unavailable the server must not return a Workflow object with a fabricated zero; the client keeps the count locally unknown until it has the Workflow entity."},"recoveryState":{"type":"string","enum":["NONE","RECONCILING","MANUAL_REQUIRED"]},"blockers":{"type":"array","items":{"$ref":"#/$defs/Blocker"}},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}}},"required":["workflowId","projectId","hostId","lifecycle","outcome","phase","displayStatus","entityRevision","dispatchPaused","activeCount","recoveryState","blockers","allowedActions"],"additionalProperties":true,"allOf":[{"if":{"properties":{"lifecycle":{"const":"ENDED"}},"required":["lifecycle"]},"then":{"properties":{"outcome":{"type":"string","enum":["COMPLETED","FAILED","CANCELLED"]}}},"else":{"properties":{"outcome":{"type":"null"}}}}]};
const schema41 = {"type":"object","properties":{"kind":{"type":"string","minLength":1,"maxLength":4096},"owner":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"scope":{"type":"string","minLength":1,"maxLength":4096},"reference":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]}},"required":["kind","owner","scope","reference"],"additionalProperties":true};
const schema42 = {"type":"object","properties":{"action":{"type":"string","enum":["POST_MESSAGE","PAUSE_DISPATCH","RESUME_DISPATCH","CANCEL_WORKFLOW","ANSWER_QUESTION","READ_CANDIDATE","ANSWER_NATIVE_DECISION","ACCEPT_TASK","REPORT_RESULT","REPORT_REVIEW","ASSIGN_QA","REQUEST_REWORK","TAKE_OVER","RETURN_CONTROL"]},"enabled":{"type":"boolean"},"reasonCode":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"expectedEntityRevision":{"$ref":"#/$defs/Seq"}},"required":["action","enabled","reasonCode","expectedEntityRevision"],"additionalProperties":true,"allOf":[{"if":{"properties":{"enabled":{"const":false}},"required":["enabled"]},"then":{"properties":{"reasonCode":{"type":"string","minLength":1,"maxLength":4096}}},"else":{"properties":{"reasonCode":{"type":"null"}}}}]};

function validate26(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate26.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.enabled === undefined) && (missing0 = "enabled")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.enabled !== undefined){
if(false !== data.enabled){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.reasonCode !== undefined){
let data1 = data.reasonCode;
if(typeof data1 === "string"){
if(func1(data1) > 4096){
const err2 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/allOf/0/then/properties/reasonCode/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(func1(data1) < 1){
const err3 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/allOf/0/then/properties/reasonCode/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
else {
const err4 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/allOf/0/then/properties/reasonCode/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.reasonCode = true;
props0.enabled = true;
}
ifClause0 = "then";
}
else {
const _errs8 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.reasonCode !== undefined){
if(data.reasonCode !== null){
const err5 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/allOf/0/else/properties/reasonCode/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
}
var _valid0 = _errs8 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.reasonCode = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err6 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.action === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "action"},message:"must have required property '"+"action"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.enabled === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "enabled"},message:"must have required property '"+"enabled"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.reasonCode === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reasonCode"},message:"must have required property '"+"reasonCode"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.action !== undefined){
let data3 = data.action;
if(typeof data3 !== "string"){
const err11 = {instancePath:instancePath+"/action",schemaPath:"#/properties/action/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(!((((((((((((((data3 === "POST_MESSAGE") || (data3 === "PAUSE_DISPATCH")) || (data3 === "RESUME_DISPATCH")) || (data3 === "CANCEL_WORKFLOW")) || (data3 === "ANSWER_QUESTION")) || (data3 === "READ_CANDIDATE")) || (data3 === "ANSWER_NATIVE_DECISION")) || (data3 === "ACCEPT_TASK")) || (data3 === "REPORT_RESULT")) || (data3 === "REPORT_REVIEW")) || (data3 === "ASSIGN_QA")) || (data3 === "REQUEST_REWORK")) || (data3 === "TAKE_OVER")) || (data3 === "RETURN_CONTROL"))){
const err12 = {instancePath:instancePath+"/action",schemaPath:"#/properties/action/enum",keyword:"enum",params:{allowedValues: schema42.properties.action.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.enabled !== undefined){
if(typeof data.enabled !== "boolean"){
const err13 = {instancePath:instancePath+"/enabled",schemaPath:"#/properties/enabled/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.reasonCode !== undefined){
let data5 = data.reasonCode;
const _errs17 = errors;
let valid6 = false;
const _errs18 = errors;
if(typeof data5 === "string"){
if(func1(data5) > 4096){
const err14 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(func1(data5) < 1){
const err15 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
var _valid1 = _errs18 === errors;
valid6 = valid6 || _valid1;
const _errs20 = errors;
if(data5 !== null){
const err17 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
var _valid1 = _errs20 === errors;
valid6 = valid6 || _valid1;
if(!valid6){
const err18 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
else {
errors = _errs17;
if(vErrors !== null){
if(_errs17){
vErrors.length = _errs17;
}
else {
vErrors = null;
}
}
}
}
if(data.expectedEntityRevision !== undefined){
let data6 = data.expectedEntityRevision;
if(typeof data6 === "string"){
if(!pattern5.test(data6)){
const err19 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
}
else {
const err21 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
validate26.errors = vErrors;
return errors === 0;
}
validate26.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate25(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate25.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.lifecycle === undefined) && (missing0 = "lifecycle")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.lifecycle !== undefined){
if("ENDED" !== data.lifecycle){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.outcome !== undefined){
let data1 = data.outcome;
if(typeof data1 !== "string"){
const err2 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/then/properties/outcome/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(!(((data1 === "COMPLETED") || (data1 === "FAILED")) || (data1 === "CANCELLED"))){
const err3 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/then/properties/outcome/enum",keyword:"enum",params:{allowedValues: schema39.allOf[0].then.properties.outcome.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.outcome = true;
props0.lifecycle = true;
}
ifClause0 = "then";
}
else {
const _errs8 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.outcome !== undefined){
if(data.outcome !== null){
const err4 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/else/properties/outcome/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
}
var _valid0 = _errs8 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.outcome = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err5 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.workflowId === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.projectId === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "projectId"},message:"must have required property '"+"projectId"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.hostId === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostId"},message:"must have required property '"+"hostId"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.lifecycle === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "lifecycle"},message:"must have required property '"+"lifecycle"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.outcome === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "outcome"},message:"must have required property '"+"outcome"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.phase === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "phase"},message:"must have required property '"+"phase"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.displayStatus === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "displayStatus"},message:"must have required property '"+"displayStatus"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.entityRevision === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.dispatchPaused === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "dispatchPaused"},message:"must have required property '"+"dispatchPaused"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.activeCount === undefined){
const err15 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "activeCount"},message:"must have required property '"+"activeCount"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(data.recoveryState === undefined){
const err16 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "recoveryState"},message:"must have required property '"+"recoveryState"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.blockers === undefined){
const err17 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "blockers"},message:"must have required property '"+"blockers"+"'"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(data.allowedActions === undefined){
const err18 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "allowedActions"},message:"must have required property '"+"allowedActions"+"'"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
if(data.workflowId !== undefined){
let data3 = data.workflowId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err19 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.projectId !== undefined){
let data4 = data.projectId;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err21 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
else {
const err22 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.hostId !== undefined){
let data5 = data.hostId;
if(typeof data5 === "string"){
if(!(formats0.test(data5))){
const err23 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
else {
const err24 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
if(data.lifecycle !== undefined){
let data6 = data.lifecycle;
if(typeof data6 !== "string"){
const err25 = {instancePath:instancePath+"/lifecycle",schemaPath:"#/properties/lifecycle/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(!(((((data6 === "DRAFT") || (data6 === "READY")) || (data6 === "ACTIVE")) || (data6 === "CANCELLING")) || (data6 === "ENDED"))){
const err26 = {instancePath:instancePath+"/lifecycle",schemaPath:"#/properties/lifecycle/enum",keyword:"enum",params:{allowedValues: schema39.properties.lifecycle.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data.outcome !== undefined){
let data7 = data.outcome;
const _errs21 = errors;
let valid6 = false;
const _errs22 = errors;
if(typeof data7 !== "string"){
const err27 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
if(!(((data7 === "COMPLETED") || (data7 === "FAILED")) || (data7 === "CANCELLED"))){
const err28 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/0/enum",keyword:"enum",params:{allowedValues: schema39.properties.outcome.anyOf[0].enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
var _valid1 = _errs22 === errors;
valid6 = valid6 || _valid1;
const _errs24 = errors;
if(data7 !== null){
const err29 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
var _valid1 = _errs24 === errors;
valid6 = valid6 || _valid1;
if(!valid6){
const err30 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
else {
errors = _errs21;
if(vErrors !== null){
if(_errs21){
vErrors.length = _errs21;
}
else {
vErrors = null;
}
}
}
}
if(data.phase !== undefined){
let data8 = data.phase;
if(typeof data8 !== "string"){
const err31 = {instancePath:instancePath+"/phase",schemaPath:"#/properties/phase/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
if(!((((((data8 === "PREPARATION") || (data8 === "PLANNING")) || (data8 === "EXECUTION")) || (data8 === "INTEGRATION")) || (data8 === "VALIDATION")) || (data8 === "DELIVERY"))){
const err32 = {instancePath:instancePath+"/phase",schemaPath:"#/properties/phase/enum",keyword:"enum",params:{allowedValues: schema39.properties.phase.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
if(data.displayStatus !== undefined){
let data9 = data.displayStatus;
if(typeof data9 === "string"){
if(func1(data9) > 4096){
const err33 = {instancePath:instancePath+"/displayStatus",schemaPath:"#/properties/displayStatus/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
if(func1(data9) < 1){
const err34 = {instancePath:instancePath+"/displayStatus",schemaPath:"#/properties/displayStatus/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
else {
const err35 = {instancePath:instancePath+"/displayStatus",schemaPath:"#/properties/displayStatus/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
}
if(data.entityRevision !== undefined){
let data10 = data.entityRevision;
if(typeof data10 === "string"){
if(!pattern5.test(data10)){
const err36 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
else {
const err37 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
if(data.dispatchPaused !== undefined){
if(typeof data.dispatchPaused !== "boolean"){
const err38 = {instancePath:instancePath+"/dispatchPaused",schemaPath:"#/properties/dispatchPaused/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
if(data.activeCount !== undefined){
let data12 = data.activeCount;
if(!(((typeof data12 == "number") && (!(data12 % 1) && !isNaN(data12))) && (isFinite(data12)))){
const err39 = {instancePath:instancePath+"/activeCount",schemaPath:"#/properties/activeCount/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
if((typeof data12 == "number") && (isFinite(data12))){
if(data12 < 0 || isNaN(data12)){
const err40 = {instancePath:instancePath+"/activeCount",schemaPath:"#/properties/activeCount/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
}
}
if(data.recoveryState !== undefined){
let data13 = data.recoveryState;
if(typeof data13 !== "string"){
const err41 = {instancePath:instancePath+"/recoveryState",schemaPath:"#/properties/recoveryState/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
if(!(((data13 === "NONE") || (data13 === "RECONCILING")) || (data13 === "MANUAL_REQUIRED"))){
const err42 = {instancePath:instancePath+"/recoveryState",schemaPath:"#/properties/recoveryState/enum",keyword:"enum",params:{allowedValues: schema39.properties.recoveryState.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
if(data.blockers !== undefined){
let data14 = data.blockers;
if(Array.isArray(data14)){
const len0 = data14.length;
for(let i0=0; i0<len0; i0++){
let data15 = data14[i0];
if(data15 && typeof data15 == "object" && !Array.isArray(data15)){
if(data15.kind === undefined){
const err43 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
if(data15.owner === undefined){
const err44 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "owner"},message:"must have required property '"+"owner"+"'"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
if(data15.scope === undefined){
const err45 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "scope"},message:"must have required property '"+"scope"+"'"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
if(data15.reference === undefined){
const err46 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "reference"},message:"must have required property '"+"reference"+"'"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
if(data15.kind !== undefined){
let data16 = data15.kind;
if(typeof data16 === "string"){
if(func1(data16) > 4096){
const err47 = {instancePath:instancePath+"/blockers/" + i0+"/kind",schemaPath:"#/$defs/Blocker/properties/kind/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
if(func1(data16) < 1){
const err48 = {instancePath:instancePath+"/blockers/" + i0+"/kind",schemaPath:"#/$defs/Blocker/properties/kind/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
}
else {
const err49 = {instancePath:instancePath+"/blockers/" + i0+"/kind",schemaPath:"#/$defs/Blocker/properties/kind/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
}
if(data15.owner !== undefined){
let data17 = data15.owner;
const _errs48 = errors;
let valid12 = false;
const _errs49 = errors;
if(typeof data17 === "string"){
if(func1(data17) > 4096){
const err50 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
if(func1(data17) < 1){
const err51 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
else {
const err52 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
var _valid2 = _errs49 === errors;
valid12 = valid12 || _valid2;
const _errs51 = errors;
if(data17 !== null){
const err53 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
var _valid2 = _errs51 === errors;
valid12 = valid12 || _valid2;
if(!valid12){
const err54 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
else {
errors = _errs48;
if(vErrors !== null){
if(_errs48){
vErrors.length = _errs48;
}
else {
vErrors = null;
}
}
}
}
if(data15.scope !== undefined){
let data18 = data15.scope;
if(typeof data18 === "string"){
if(func1(data18) > 4096){
const err55 = {instancePath:instancePath+"/blockers/" + i0+"/scope",schemaPath:"#/$defs/Blocker/properties/scope/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
if(func1(data18) < 1){
const err56 = {instancePath:instancePath+"/blockers/" + i0+"/scope",schemaPath:"#/$defs/Blocker/properties/scope/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
}
else {
const err57 = {instancePath:instancePath+"/blockers/" + i0+"/scope",schemaPath:"#/$defs/Blocker/properties/scope/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err57];
}
else {
vErrors.push(err57);
}
errors++;
}
}
if(data15.reference !== undefined){
let data19 = data15.reference;
const _errs56 = errors;
let valid13 = false;
const _errs57 = errors;
if(typeof data19 === "string"){
if(func1(data19) > 4096){
const err58 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err58];
}
else {
vErrors.push(err58);
}
errors++;
}
if(func1(data19) < 1){
const err59 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err59];
}
else {
vErrors.push(err59);
}
errors++;
}
}
else {
const err60 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err60];
}
else {
vErrors.push(err60);
}
errors++;
}
var _valid3 = _errs57 === errors;
valid13 = valid13 || _valid3;
const _errs59 = errors;
if(data19 !== null){
const err61 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err61];
}
else {
vErrors.push(err61);
}
errors++;
}
var _valid3 = _errs59 === errors;
valid13 = valid13 || _valid3;
if(!valid13){
const err62 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err62];
}
else {
vErrors.push(err62);
}
errors++;
}
else {
errors = _errs56;
if(vErrors !== null){
if(_errs56){
vErrors.length = _errs56;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err63 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err63];
}
else {
vErrors.push(err63);
}
errors++;
}
}
}
else {
const err64 = {instancePath:instancePath+"/blockers",schemaPath:"#/properties/blockers/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err64];
}
else {
vErrors.push(err64);
}
errors++;
}
}
if(data.allowedActions !== undefined){
let data20 = data.allowedActions;
if(Array.isArray(data20)){
const len1 = data20.length;
for(let i1=0; i1<len1; i1++){
if(!(validate26(data20[i1], {instancePath:instancePath+"/allowedActions/" + i1,parentData:data20,parentDataProperty:i1,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate26.errors : vErrors.concat(validate26.errors);
errors = vErrors.length;
}
}
}
else {
const err65 = {instancePath:instancePath+"/allowedActions",schemaPath:"#/properties/allowedActions/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err65];
}
else {
vErrors.push(err65);
}
errors++;
}
}
}
else {
const err66 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err66];
}
else {
vErrors.push(err66);
}
errors++;
}
validate25.errors = vErrors;
return errors === 0;
}
validate25.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema44 = {"type":"object","properties":{"taskId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"lifecycle":{"type":"string","enum":["DRAFT","READY","ACTIVE","REVIEW_PENDING","CANCELLING","ENDED"]},"outcome":{"anyOf":[{"type":"string","enum":["ACCEPTED","FAILED","CANCELLED","SUPERSEDED"]},{"type":"null"}]},"entityRevision":{"$ref":"#/$defs/Seq"},"contractRevision":{"$ref":"#/$defs/Seq"},"currentAttemptId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"displayStatus":{"type":"string","minLength":1,"maxLength":4096},"blockers":{"type":"array","items":{"$ref":"#/$defs/Blocker"}},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}}},"required":["taskId","workflowId","lifecycle","outcome","entityRevision","contractRevision","currentAttemptId","displayStatus","blockers","allowedActions"],"additionalProperties":true,"allOf":[{"if":{"properties":{"lifecycle":{"const":"ENDED"}},"required":["lifecycle"]},"then":{"properties":{"outcome":{"type":"string","enum":["ACCEPTED","FAILED","CANCELLED","SUPERSEDED"]}}},"else":{"properties":{"outcome":{"type":"null"}}}}]};

function validate29(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate29.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.lifecycle === undefined) && (missing0 = "lifecycle")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.lifecycle !== undefined){
if("ENDED" !== data.lifecycle){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.outcome !== undefined){
let data1 = data.outcome;
if(typeof data1 !== "string"){
const err2 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/then/properties/outcome/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(!((((data1 === "ACCEPTED") || (data1 === "FAILED")) || (data1 === "CANCELLED")) || (data1 === "SUPERSEDED"))){
const err3 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/then/properties/outcome/enum",keyword:"enum",params:{allowedValues: schema44.allOf[0].then.properties.outcome.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.outcome = true;
props0.lifecycle = true;
}
ifClause0 = "then";
}
else {
const _errs8 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.outcome !== undefined){
if(data.outcome !== null){
const err4 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/else/properties/outcome/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
}
var _valid0 = _errs8 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.outcome = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err5 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.taskId === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "taskId"},message:"must have required property '"+"taskId"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.workflowId === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.lifecycle === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "lifecycle"},message:"must have required property '"+"lifecycle"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.outcome === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "outcome"},message:"must have required property '"+"outcome"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.entityRevision === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.contractRevision === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "contractRevision"},message:"must have required property '"+"contractRevision"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.currentAttemptId === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "currentAttemptId"},message:"must have required property '"+"currentAttemptId"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.displayStatus === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "displayStatus"},message:"must have required property '"+"displayStatus"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.blockers === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "blockers"},message:"must have required property '"+"blockers"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.allowedActions === undefined){
const err15 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "allowedActions"},message:"must have required property '"+"allowedActions"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(data.taskId !== undefined){
let data3 = data.taskId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err16 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
else {
const err17 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
if(data.workflowId !== undefined){
let data4 = data.workflowId;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err18 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
else {
const err19 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
if(data.lifecycle !== undefined){
let data5 = data.lifecycle;
if(typeof data5 !== "string"){
const err20 = {instancePath:instancePath+"/lifecycle",schemaPath:"#/properties/lifecycle/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(!((((((data5 === "DRAFT") || (data5 === "READY")) || (data5 === "ACTIVE")) || (data5 === "REVIEW_PENDING")) || (data5 === "CANCELLING")) || (data5 === "ENDED"))){
const err21 = {instancePath:instancePath+"/lifecycle",schemaPath:"#/properties/lifecycle/enum",keyword:"enum",params:{allowedValues: schema44.properties.lifecycle.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
if(data.outcome !== undefined){
let data6 = data.outcome;
const _errs19 = errors;
let valid6 = false;
const _errs20 = errors;
if(typeof data6 !== "string"){
const err22 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
if(!((((data6 === "ACCEPTED") || (data6 === "FAILED")) || (data6 === "CANCELLED")) || (data6 === "SUPERSEDED"))){
const err23 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/0/enum",keyword:"enum",params:{allowedValues: schema44.properties.outcome.anyOf[0].enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
var _valid1 = _errs20 === errors;
valid6 = valid6 || _valid1;
const _errs22 = errors;
if(data6 !== null){
const err24 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
var _valid1 = _errs22 === errors;
valid6 = valid6 || _valid1;
if(!valid6){
const err25 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
else {
errors = _errs19;
if(vErrors !== null){
if(_errs19){
vErrors.length = _errs19;
}
else {
vErrors = null;
}
}
}
}
if(data.entityRevision !== undefined){
let data7 = data.entityRevision;
if(typeof data7 === "string"){
if(!pattern5.test(data7)){
const err26 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
else {
const err27 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
if(data.contractRevision !== undefined){
let data8 = data.contractRevision;
if(typeof data8 === "string"){
if(!pattern5.test(data8)){
const err28 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
else {
const err29 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
if(data.currentAttemptId !== undefined){
let data9 = data.currentAttemptId;
const _errs31 = errors;
let valid9 = false;
const _errs32 = errors;
if(typeof data9 === "string"){
if(!(formats0.test(data9))){
const err30 = {instancePath:instancePath+"/currentAttemptId",schemaPath:"#/properties/currentAttemptId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
else {
const err31 = {instancePath:instancePath+"/currentAttemptId",schemaPath:"#/properties/currentAttemptId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
var _valid2 = _errs32 === errors;
valid9 = valid9 || _valid2;
const _errs34 = errors;
if(data9 !== null){
const err32 = {instancePath:instancePath+"/currentAttemptId",schemaPath:"#/properties/currentAttemptId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
var _valid2 = _errs34 === errors;
valid9 = valid9 || _valid2;
if(!valid9){
const err33 = {instancePath:instancePath+"/currentAttemptId",schemaPath:"#/properties/currentAttemptId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
else {
errors = _errs31;
if(vErrors !== null){
if(_errs31){
vErrors.length = _errs31;
}
else {
vErrors = null;
}
}
}
}
if(data.displayStatus !== undefined){
let data10 = data.displayStatus;
if(typeof data10 === "string"){
if(func1(data10) > 4096){
const err34 = {instancePath:instancePath+"/displayStatus",schemaPath:"#/properties/displayStatus/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
if(func1(data10) < 1){
const err35 = {instancePath:instancePath+"/displayStatus",schemaPath:"#/properties/displayStatus/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
}
else {
const err36 = {instancePath:instancePath+"/displayStatus",schemaPath:"#/properties/displayStatus/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
if(data.blockers !== undefined){
let data11 = data.blockers;
if(Array.isArray(data11)){
const len0 = data11.length;
for(let i0=0; i0<len0; i0++){
let data12 = data11[i0];
if(data12 && typeof data12 == "object" && !Array.isArray(data12)){
if(data12.kind === undefined){
const err37 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
if(data12.owner === undefined){
const err38 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "owner"},message:"must have required property '"+"owner"+"'"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
if(data12.scope === undefined){
const err39 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "scope"},message:"must have required property '"+"scope"+"'"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
if(data12.reference === undefined){
const err40 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/required",keyword:"required",params:{missingProperty: "reference"},message:"must have required property '"+"reference"+"'"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
if(data12.kind !== undefined){
let data13 = data12.kind;
if(typeof data13 === "string"){
if(func1(data13) > 4096){
const err41 = {instancePath:instancePath+"/blockers/" + i0+"/kind",schemaPath:"#/$defs/Blocker/properties/kind/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
if(func1(data13) < 1){
const err42 = {instancePath:instancePath+"/blockers/" + i0+"/kind",schemaPath:"#/$defs/Blocker/properties/kind/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
else {
const err43 = {instancePath:instancePath+"/blockers/" + i0+"/kind",schemaPath:"#/$defs/Blocker/properties/kind/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
}
if(data12.owner !== undefined){
let data14 = data12.owner;
const _errs47 = errors;
let valid14 = false;
const _errs48 = errors;
if(typeof data14 === "string"){
if(func1(data14) > 4096){
const err44 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
if(func1(data14) < 1){
const err45 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
}
else {
const err46 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
var _valid3 = _errs48 === errors;
valid14 = valid14 || _valid3;
const _errs50 = errors;
if(data14 !== null){
const err47 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
var _valid3 = _errs50 === errors;
valid14 = valid14 || _valid3;
if(!valid14){
const err48 = {instancePath:instancePath+"/blockers/" + i0+"/owner",schemaPath:"#/$defs/Blocker/properties/owner/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
else {
errors = _errs47;
if(vErrors !== null){
if(_errs47){
vErrors.length = _errs47;
}
else {
vErrors = null;
}
}
}
}
if(data12.scope !== undefined){
let data15 = data12.scope;
if(typeof data15 === "string"){
if(func1(data15) > 4096){
const err49 = {instancePath:instancePath+"/blockers/" + i0+"/scope",schemaPath:"#/$defs/Blocker/properties/scope/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
if(func1(data15) < 1){
const err50 = {instancePath:instancePath+"/blockers/" + i0+"/scope",schemaPath:"#/$defs/Blocker/properties/scope/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
}
else {
const err51 = {instancePath:instancePath+"/blockers/" + i0+"/scope",schemaPath:"#/$defs/Blocker/properties/scope/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
if(data12.reference !== undefined){
let data16 = data12.reference;
const _errs55 = errors;
let valid15 = false;
const _errs56 = errors;
if(typeof data16 === "string"){
if(func1(data16) > 4096){
const err52 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
if(func1(data16) < 1){
const err53 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
}
else {
const err54 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
var _valid4 = _errs56 === errors;
valid15 = valid15 || _valid4;
const _errs58 = errors;
if(data16 !== null){
const err55 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
var _valid4 = _errs58 === errors;
valid15 = valid15 || _valid4;
if(!valid15){
const err56 = {instancePath:instancePath+"/blockers/" + i0+"/reference",schemaPath:"#/$defs/Blocker/properties/reference/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
else {
errors = _errs55;
if(vErrors !== null){
if(_errs55){
vErrors.length = _errs55;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err57 = {instancePath:instancePath+"/blockers/" + i0,schemaPath:"#/$defs/Blocker/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err57];
}
else {
vErrors.push(err57);
}
errors++;
}
}
}
else {
const err58 = {instancePath:instancePath+"/blockers",schemaPath:"#/properties/blockers/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err58];
}
else {
vErrors.push(err58);
}
errors++;
}
}
if(data.allowedActions !== undefined){
let data17 = data.allowedActions;
if(Array.isArray(data17)){
const len1 = data17.length;
for(let i1=0; i1<len1; i1++){
if(!(validate26(data17[i1], {instancePath:instancePath+"/allowedActions/" + i1,parentData:data17,parentDataProperty:i1,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate26.errors : vErrors.concat(validate26.errors);
errors = vErrors.length;
}
}
}
else {
const err59 = {instancePath:instancePath+"/allowedActions",schemaPath:"#/properties/allowedActions/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err59];
}
else {
vErrors.push(err59);
}
errors++;
}
}
}
else {
const err60 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err60];
}
else {
vErrors.push(err60);
}
errors++;
}
validate29.errors = vErrors;
return errors === 0;
}
validate29.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema48 = {"type":"object","properties":{"attemptId":{"type":"string","format":"uuid"},"taskId":{"type":"string","format":"uuid"},"lifecycle":{"type":"string","enum":["CREATED","ADMITTED","ACTIVE","STOPPING","ENDED"]},"outcome":{"anyOf":[{"type":"string","enum":["COMPLETED","FAILED","CANCELLED","INTERRUPTED","SUPERSEDED"]},{"type":"null"}]},"entityRevision":{"$ref":"#/$defs/Seq"},"bindingId":{"type":"string","format":"uuid"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"currentTurnId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"superseding":{"type":"boolean"},"resultId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"acceptanceReceipt":{"anyOf":[{"$ref":"#/$defs/AcceptanceReceipt"},{"type":"null"}]}},"required":["attemptId","taskId","lifecycle","outcome","entityRevision","bindingId","bindingGeneration","currentTurnId","superseding","resultId","acceptanceReceipt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"lifecycle":{"const":"ENDED"}},"required":["lifecycle"]},"then":{"properties":{"outcome":{"type":"string","enum":["COMPLETED","FAILED","CANCELLED","INTERRUPTED","SUPERSEDED"]}}},"else":{"properties":{"outcome":{"type":"null"}}}}]};
const schema51 = {"type":"object","properties":{"messageId":{"type":"string","format":"uuid"},"messageRevision":{"$ref":"#/$defs/Seq"},"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"contractRevision":{"$ref":"#/$defs/Seq"},"inputDigest":{"$ref":"#/$defs/Digest"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"receivedAt":{"type":"string","format":"date-time"},"source":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_RECEIVE_TURN"]}},"required":["messageId","messageRevision","taskId","attemptId","contractRevision","inputDigest","bindingGeneration","receivedAt","source"],"additionalProperties":true};

function validate33(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate33.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.messageId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "messageId"},message:"must have required property '"+"messageId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.messageRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "messageRevision"},message:"must have required property '"+"messageRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.taskId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "taskId"},message:"must have required property '"+"taskId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.attemptId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "attemptId"},message:"must have required property '"+"attemptId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.contractRevision === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "contractRevision"},message:"must have required property '"+"contractRevision"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.inputDigest === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "inputDigest"},message:"must have required property '"+"inputDigest"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.bindingGeneration === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingGeneration"},message:"must have required property '"+"bindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.receivedAt === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "receivedAt"},message:"must have required property '"+"receivedAt"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.source === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "source"},message:"must have required property '"+"source"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.messageId !== undefined){
let data0 = data.messageId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err9 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.messageRevision !== undefined){
let data1 = data.messageRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err11 = {instancePath:instancePath+"/messageRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
else {
const err12 = {instancePath:instancePath+"/messageRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.taskId !== undefined){
let data2 = data.taskId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err13 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.attemptId !== undefined){
let data3 = data.attemptId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err15 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.contractRevision !== undefined){
let data4 = data.contractRevision;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err17 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.inputDigest !== undefined){
let data5 = data.inputDigest;
if(typeof data5 === "string"){
if(!pattern4.test(data5)){
const err19 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.bindingGeneration !== undefined){
let data6 = data.bindingGeneration;
if(typeof data6 === "string"){
if(!pattern5.test(data6)){
const err21 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
else {
const err22 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.receivedAt !== undefined){
let data7 = data.receivedAt;
if(typeof data7 === "string"){
if(!(formats8.validate(data7))){
const err23 = {instancePath:instancePath+"/receivedAt",schemaPath:"#/properties/receivedAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
else {
const err24 = {instancePath:instancePath+"/receivedAt",schemaPath:"#/properties/receivedAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
if(data.source !== undefined){
let data8 = data.source;
if(typeof data8 !== "string"){
const err25 = {instancePath:instancePath+"/source",schemaPath:"#/properties/source/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(!(((data8 === "TOOL_ACK") || (data8 === "BOUNDARY_MANIFEST")) || (data8 === "RESTRICTED_RECEIVE_TURN"))){
const err26 = {instancePath:instancePath+"/source",schemaPath:"#/properties/source/enum",keyword:"enum",params:{allowedValues: schema51.properties.source.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
}
else {
const err27 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
validate33.errors = vErrors;
return errors === 0;
}
validate33.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate32(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate32.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.lifecycle === undefined) && (missing0 = "lifecycle")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.lifecycle !== undefined){
if("ENDED" !== data.lifecycle){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.outcome !== undefined){
let data1 = data.outcome;
if(typeof data1 !== "string"){
const err2 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/then/properties/outcome/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(!(((((data1 === "COMPLETED") || (data1 === "FAILED")) || (data1 === "CANCELLED")) || (data1 === "INTERRUPTED")) || (data1 === "SUPERSEDED"))){
const err3 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/then/properties/outcome/enum",keyword:"enum",params:{allowedValues: schema48.allOf[0].then.properties.outcome.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.outcome = true;
props0.lifecycle = true;
}
ifClause0 = "then";
}
else {
const _errs8 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.outcome !== undefined){
if(data.outcome !== null){
const err4 = {instancePath:instancePath+"/outcome",schemaPath:"#/allOf/0/else/properties/outcome/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
}
var _valid0 = _errs8 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.outcome = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err5 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.attemptId === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "attemptId"},message:"must have required property '"+"attemptId"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.taskId === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "taskId"},message:"must have required property '"+"taskId"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.lifecycle === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "lifecycle"},message:"must have required property '"+"lifecycle"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.outcome === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "outcome"},message:"must have required property '"+"outcome"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.entityRevision === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.bindingId === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingId"},message:"must have required property '"+"bindingId"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.bindingGeneration === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingGeneration"},message:"must have required property '"+"bindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.currentTurnId === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "currentTurnId"},message:"must have required property '"+"currentTurnId"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.superseding === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "superseding"},message:"must have required property '"+"superseding"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.resultId === undefined){
const err15 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(data.acceptanceReceipt === undefined){
const err16 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceReceipt"},message:"must have required property '"+"acceptanceReceipt"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.attemptId !== undefined){
let data3 = data.attemptId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err17 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.taskId !== undefined){
let data4 = data.taskId;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err19 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.lifecycle !== undefined){
let data5 = data.lifecycle;
if(typeof data5 !== "string"){
const err21 = {instancePath:instancePath+"/lifecycle",schemaPath:"#/properties/lifecycle/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(!(((((data5 === "CREATED") || (data5 === "ADMITTED")) || (data5 === "ACTIVE")) || (data5 === "STOPPING")) || (data5 === "ENDED"))){
const err22 = {instancePath:instancePath+"/lifecycle",schemaPath:"#/properties/lifecycle/enum",keyword:"enum",params:{allowedValues: schema48.properties.lifecycle.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.outcome !== undefined){
let data6 = data.outcome;
const _errs19 = errors;
let valid6 = false;
const _errs20 = errors;
if(typeof data6 !== "string"){
const err23 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
if(!(((((data6 === "COMPLETED") || (data6 === "FAILED")) || (data6 === "CANCELLED")) || (data6 === "INTERRUPTED")) || (data6 === "SUPERSEDED"))){
const err24 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/0/enum",keyword:"enum",params:{allowedValues: schema48.properties.outcome.anyOf[0].enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
var _valid1 = _errs20 === errors;
valid6 = valid6 || _valid1;
const _errs22 = errors;
if(data6 !== null){
const err25 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
var _valid1 = _errs22 === errors;
valid6 = valid6 || _valid1;
if(!valid6){
const err26 = {instancePath:instancePath+"/outcome",schemaPath:"#/properties/outcome/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
else {
errors = _errs19;
if(vErrors !== null){
if(_errs19){
vErrors.length = _errs19;
}
else {
vErrors = null;
}
}
}
}
if(data.entityRevision !== undefined){
let data7 = data.entityRevision;
if(typeof data7 === "string"){
if(!pattern5.test(data7)){
const err27 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
else {
const err28 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
if(data.bindingId !== undefined){
let data8 = data.bindingId;
if(typeof data8 === "string"){
if(!(formats0.test(data8))){
const err29 = {instancePath:instancePath+"/bindingId",schemaPath:"#/properties/bindingId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
else {
const err30 = {instancePath:instancePath+"/bindingId",schemaPath:"#/properties/bindingId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.bindingGeneration !== undefined){
let data9 = data.bindingGeneration;
if(typeof data9 === "string"){
if(!pattern5.test(data9)){
const err31 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
else {
const err32 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
if(data.currentTurnId !== undefined){
let data10 = data.currentTurnId;
const _errs33 = errors;
let valid9 = false;
const _errs34 = errors;
if(typeof data10 === "string"){
if(!(formats0.test(data10))){
const err33 = {instancePath:instancePath+"/currentTurnId",schemaPath:"#/properties/currentTurnId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
else {
const err34 = {instancePath:instancePath+"/currentTurnId",schemaPath:"#/properties/currentTurnId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
var _valid2 = _errs34 === errors;
valid9 = valid9 || _valid2;
const _errs36 = errors;
if(data10 !== null){
const err35 = {instancePath:instancePath+"/currentTurnId",schemaPath:"#/properties/currentTurnId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
var _valid2 = _errs36 === errors;
valid9 = valid9 || _valid2;
if(!valid9){
const err36 = {instancePath:instancePath+"/currentTurnId",schemaPath:"#/properties/currentTurnId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
else {
errors = _errs33;
if(vErrors !== null){
if(_errs33){
vErrors.length = _errs33;
}
else {
vErrors = null;
}
}
}
}
if(data.superseding !== undefined){
if(typeof data.superseding !== "boolean"){
const err37 = {instancePath:instancePath+"/superseding",schemaPath:"#/properties/superseding/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
if(data.resultId !== undefined){
let data12 = data.resultId;
const _errs41 = errors;
let valid10 = false;
const _errs42 = errors;
if(typeof data12 === "string"){
if(!(formats0.test(data12))){
const err38 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
else {
const err39 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
var _valid3 = _errs42 === errors;
valid10 = valid10 || _valid3;
const _errs44 = errors;
if(data12 !== null){
const err40 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
var _valid3 = _errs44 === errors;
valid10 = valid10 || _valid3;
if(!valid10){
const err41 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
else {
errors = _errs41;
if(vErrors !== null){
if(_errs41){
vErrors.length = _errs41;
}
else {
vErrors = null;
}
}
}
}
if(data.acceptanceReceipt !== undefined){
let data13 = data.acceptanceReceipt;
const _errs47 = errors;
let valid11 = false;
const _errs48 = errors;
if(!(validate33(data13, {instancePath:instancePath+"/acceptanceReceipt",parentData:data,parentDataProperty:"acceptanceReceipt",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate33.errors : vErrors.concat(validate33.errors);
errors = vErrors.length;
}
var _valid4 = _errs48 === errors;
valid11 = valid11 || _valid4;
const _errs49 = errors;
if(data13 !== null){
const err42 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/properties/acceptanceReceipt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
var _valid4 = _errs49 === errors;
valid11 = valid11 || _valid4;
if(!valid11){
const err43 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/properties/acceptanceReceipt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
else {
errors = _errs47;
if(vErrors !== null){
if(_errs47){
vErrors.length = _errs47;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err44 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
validate32.errors = vErrors;
return errors === 0;
}
validate32.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema56 = {"type":"object","properties":{"turnId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"runId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"turnPurpose":{"type":"string","enum":["RECEIVE","EXECUTE","RECEIVE_AND_EXECUTE"]},"entityRevision":{"$ref":"#/$defs/Seq"}},"required":["turnId","attemptId","runId","turnPurpose","entityRevision"],"additionalProperties":true};

function validate36(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate36.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.turnId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "turnId"},message:"must have required property '"+"turnId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.attemptId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "attemptId"},message:"must have required property '"+"attemptId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.runId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "runId"},message:"must have required property '"+"runId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.turnPurpose === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "turnPurpose"},message:"must have required property '"+"turnPurpose"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.entityRevision === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.turnId !== undefined){
let data0 = data.turnId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err5 = {instancePath:instancePath+"/turnId",schemaPath:"#/properties/turnId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
else {
const err6 = {instancePath:instancePath+"/turnId",schemaPath:"#/properties/turnId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.attemptId !== undefined){
let data1 = data.attemptId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.runId !== undefined){
let data2 = data.runId;
const _errs7 = errors;
let valid1 = false;
const _errs8 = errors;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err9 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
var _valid0 = _errs8 === errors;
valid1 = valid1 || _valid0;
const _errs10 = errors;
if(data2 !== null){
const err11 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
var _valid0 = _errs10 === errors;
valid1 = valid1 || _valid0;
if(!valid1){
const err12 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
else {
errors = _errs7;
if(vErrors !== null){
if(_errs7){
vErrors.length = _errs7;
}
else {
vErrors = null;
}
}
}
}
if(data.turnPurpose !== undefined){
let data3 = data.turnPurpose;
if(typeof data3 !== "string"){
const err13 = {instancePath:instancePath+"/turnPurpose",schemaPath:"#/properties/turnPurpose/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(!(((data3 === "RECEIVE") || (data3 === "EXECUTE")) || (data3 === "RECEIVE_AND_EXECUTE"))){
const err14 = {instancePath:instancePath+"/turnPurpose",schemaPath:"#/properties/turnPurpose/enum",keyword:"enum",params:{allowedValues: schema56.properties.turnPurpose.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.entityRevision !== undefined){
let data4 = data.entityRevision;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err15 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
}
else {
const err17 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
validate36.errors = vErrors;
return errors === 0;
}
validate36.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema58 = {"type":"object","properties":{"bindingId":{"type":"string","format":"uuid"},"generation":{"$ref":"#/$defs/Seq"},"role":{"type":"string","enum":["COORDINATOR","DEVELOPER","QA","INTEGRATOR"]},"profileSnapshotId":{"type":"string","format":"uuid"},"conversationId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"workspaceId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"executionContextId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]}},"required":["bindingId","generation","role","profileSnapshotId","conversationId","workspaceId","executionContextId"],"additionalProperties":true};

function validate38(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate38.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.bindingId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingId"},message:"must have required property '"+"bindingId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.generation === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "generation"},message:"must have required property '"+"generation"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.role === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "role"},message:"must have required property '"+"role"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.profileSnapshotId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "profileSnapshotId"},message:"must have required property '"+"profileSnapshotId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.conversationId === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "conversationId"},message:"must have required property '"+"conversationId"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.workspaceId === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workspaceId"},message:"must have required property '"+"workspaceId"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.executionContextId === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "executionContextId"},message:"must have required property '"+"executionContextId"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.bindingId !== undefined){
let data0 = data.bindingId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err7 = {instancePath:instancePath+"/bindingId",schemaPath:"#/properties/bindingId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/bindingId",schemaPath:"#/properties/bindingId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.generation !== undefined){
let data1 = data.generation;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err9 = {instancePath:instancePath+"/generation",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/generation",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.role !== undefined){
let data2 = data.role;
if(typeof data2 !== "string"){
const err11 = {instancePath:instancePath+"/role",schemaPath:"#/properties/role/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(!((((data2 === "COORDINATOR") || (data2 === "DEVELOPER")) || (data2 === "QA")) || (data2 === "INTEGRATOR"))){
const err12 = {instancePath:instancePath+"/role",schemaPath:"#/properties/role/enum",keyword:"enum",params:{allowedValues: schema58.properties.role.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.profileSnapshotId !== undefined){
let data3 = data.profileSnapshotId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err13 = {instancePath:instancePath+"/profileSnapshotId",schemaPath:"#/properties/profileSnapshotId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/profileSnapshotId",schemaPath:"#/properties/profileSnapshotId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.conversationId !== undefined){
let data4 = data.conversationId;
const _errs12 = errors;
let valid2 = false;
const _errs13 = errors;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err15 = {instancePath:instancePath+"/conversationId",schemaPath:"#/properties/conversationId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/conversationId",schemaPath:"#/properties/conversationId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
var _valid0 = _errs13 === errors;
valid2 = valid2 || _valid0;
const _errs15 = errors;
if(data4 !== null){
const err17 = {instancePath:instancePath+"/conversationId",schemaPath:"#/properties/conversationId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
var _valid0 = _errs15 === errors;
valid2 = valid2 || _valid0;
if(!valid2){
const err18 = {instancePath:instancePath+"/conversationId",schemaPath:"#/properties/conversationId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
else {
errors = _errs12;
if(vErrors !== null){
if(_errs12){
vErrors.length = _errs12;
}
else {
vErrors = null;
}
}
}
}
if(data.workspaceId !== undefined){
let data5 = data.workspaceId;
const _errs18 = errors;
let valid3 = false;
const _errs19 = errors;
if(typeof data5 === "string"){
if(!(formats0.test(data5))){
const err19 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
var _valid1 = _errs19 === errors;
valid3 = valid3 || _valid1;
const _errs21 = errors;
if(data5 !== null){
const err21 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
var _valid1 = _errs21 === errors;
valid3 = valid3 || _valid1;
if(!valid3){
const err22 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
else {
errors = _errs18;
if(vErrors !== null){
if(_errs18){
vErrors.length = _errs18;
}
else {
vErrors = null;
}
}
}
}
if(data.executionContextId !== undefined){
let data6 = data.executionContextId;
const _errs24 = errors;
let valid4 = false;
const _errs25 = errors;
if(typeof data6 === "string"){
if(!(formats0.test(data6))){
const err23 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
else {
const err24 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
var _valid2 = _errs25 === errors;
valid4 = valid4 || _valid2;
const _errs27 = errors;
if(data6 !== null){
const err25 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
var _valid2 = _errs27 === errors;
valid4 = valid4 || _valid2;
if(!valid4){
const err26 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
else {
errors = _errs24;
if(vErrors !== null){
if(_errs24){
vErrors.length = _errs24;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err27 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
validate38.errors = vErrors;
return errors === 0;
}
validate38.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema60 = {"type":"object","properties":{"profileSnapshotId":{"type":"string","format":"uuid"},"harness":{"type":"string","minLength":1,"maxLength":4096},"harnessVersion":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"model":{"type":"string","minLength":1,"maxLength":4096},"acceptanceMode":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_TWO_TURN"],"description":"Frozen task-acceptance evidence mode: TOOL_ACK, BOUNDARY_MANIFEST, or RESTRICTED_TWO_TURN. RESTRICTED_TWO_TURN corresponds to receipt source RESTRICTED_RECEIVE_TURN. Independent of requestedMode."},"facts":{"type":"array","items":{"$ref":"#/$defs/ProfileFact"}},"capabilityEvidenceRefs":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}}},"required":["profileSnapshotId","harness","harnessVersion","model","acceptanceMode","facts","capabilityEvidenceRefs"],"additionalProperties":true,"description":"Frozen non-secret profile facts; qualification is separately evidenced."};
const schema61 = {"type":"object","properties":{"field":{"type":"string","minLength":1,"maxLength":4096},"requested":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"observed":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"applied":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"unknown":{"type":"boolean"},"evidenceRefs":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}}},"required":["field","requested","observed","applied","unknown","evidenceRefs"],"additionalProperties":true};

function validate40(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate40.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.profileSnapshotId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "profileSnapshotId"},message:"must have required property '"+"profileSnapshotId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.harness === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "harness"},message:"must have required property '"+"harness"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.harnessVersion === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "harnessVersion"},message:"must have required property '"+"harnessVersion"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.model === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "model"},message:"must have required property '"+"model"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.acceptanceMode === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceMode"},message:"must have required property '"+"acceptanceMode"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.facts === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "facts"},message:"must have required property '"+"facts"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.capabilityEvidenceRefs === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "capabilityEvidenceRefs"},message:"must have required property '"+"capabilityEvidenceRefs"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.profileSnapshotId !== undefined){
let data0 = data.profileSnapshotId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err7 = {instancePath:instancePath+"/profileSnapshotId",schemaPath:"#/properties/profileSnapshotId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/profileSnapshotId",schemaPath:"#/properties/profileSnapshotId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.harness !== undefined){
let data1 = data.harness;
if(typeof data1 === "string"){
if(func1(data1) > 4096){
const err9 = {instancePath:instancePath+"/harness",schemaPath:"#/properties/harness/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(func1(data1) < 1){
const err10 = {instancePath:instancePath+"/harness",schemaPath:"#/properties/harness/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
else {
const err11 = {instancePath:instancePath+"/harness",schemaPath:"#/properties/harness/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.harnessVersion !== undefined){
let data2 = data.harnessVersion;
const _errs7 = errors;
let valid1 = false;
const _errs8 = errors;
if(typeof data2 === "string"){
if(func1(data2) > 4096){
const err12 = {instancePath:instancePath+"/harnessVersion",schemaPath:"#/properties/harnessVersion/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(func1(data2) < 1){
const err13 = {instancePath:instancePath+"/harnessVersion",schemaPath:"#/properties/harnessVersion/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/harnessVersion",schemaPath:"#/properties/harnessVersion/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
var _valid0 = _errs8 === errors;
valid1 = valid1 || _valid0;
const _errs10 = errors;
if(data2 !== null){
const err15 = {instancePath:instancePath+"/harnessVersion",schemaPath:"#/properties/harnessVersion/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
var _valid0 = _errs10 === errors;
valid1 = valid1 || _valid0;
if(!valid1){
const err16 = {instancePath:instancePath+"/harnessVersion",schemaPath:"#/properties/harnessVersion/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
else {
errors = _errs7;
if(vErrors !== null){
if(_errs7){
vErrors.length = _errs7;
}
else {
vErrors = null;
}
}
}
}
if(data.model !== undefined){
let data3 = data.model;
if(typeof data3 === "string"){
if(func1(data3) > 4096){
const err17 = {instancePath:instancePath+"/model",schemaPath:"#/properties/model/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(func1(data3) < 1){
const err18 = {instancePath:instancePath+"/model",schemaPath:"#/properties/model/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
else {
const err19 = {instancePath:instancePath+"/model",schemaPath:"#/properties/model/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
if(data.acceptanceMode !== undefined){
let data4 = data.acceptanceMode;
if(typeof data4 !== "string"){
const err20 = {instancePath:instancePath+"/acceptanceMode",schemaPath:"#/properties/acceptanceMode/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(!(((data4 === "TOOL_ACK") || (data4 === "BOUNDARY_MANIFEST")) || (data4 === "RESTRICTED_TWO_TURN"))){
const err21 = {instancePath:instancePath+"/acceptanceMode",schemaPath:"#/properties/acceptanceMode/enum",keyword:"enum",params:{allowedValues: schema60.properties.acceptanceMode.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
if(data.facts !== undefined){
let data5 = data.facts;
if(Array.isArray(data5)){
const len0 = data5.length;
for(let i0=0; i0<len0; i0++){
let data6 = data5[i0];
if(data6 && typeof data6 == "object" && !Array.isArray(data6)){
if(data6.field === undefined){
const err22 = {instancePath:instancePath+"/facts/" + i0,schemaPath:"#/$defs/ProfileFact/required",keyword:"required",params:{missingProperty: "field"},message:"must have required property '"+"field"+"'"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
if(data6.requested === undefined){
const err23 = {instancePath:instancePath+"/facts/" + i0,schemaPath:"#/$defs/ProfileFact/required",keyword:"required",params:{missingProperty: "requested"},message:"must have required property '"+"requested"+"'"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
if(data6.observed === undefined){
const err24 = {instancePath:instancePath+"/facts/" + i0,schemaPath:"#/$defs/ProfileFact/required",keyword:"required",params:{missingProperty: "observed"},message:"must have required property '"+"observed"+"'"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(data6.applied === undefined){
const err25 = {instancePath:instancePath+"/facts/" + i0,schemaPath:"#/$defs/ProfileFact/required",keyword:"required",params:{missingProperty: "applied"},message:"must have required property '"+"applied"+"'"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(data6.unknown === undefined){
const err26 = {instancePath:instancePath+"/facts/" + i0,schemaPath:"#/$defs/ProfileFact/required",keyword:"required",params:{missingProperty: "unknown"},message:"must have required property '"+"unknown"+"'"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
if(data6.evidenceRefs === undefined){
const err27 = {instancePath:instancePath+"/facts/" + i0,schemaPath:"#/$defs/ProfileFact/required",keyword:"required",params:{missingProperty: "evidenceRefs"},message:"must have required property '"+"evidenceRefs"+"'"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
if(data6.field !== undefined){
let data7 = data6.field;
if(typeof data7 === "string"){
if(func1(data7) > 4096){
const err28 = {instancePath:instancePath+"/facts/" + i0+"/field",schemaPath:"#/$defs/ProfileFact/properties/field/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
if(func1(data7) < 1){
const err29 = {instancePath:instancePath+"/facts/" + i0+"/field",schemaPath:"#/$defs/ProfileFact/properties/field/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
else {
const err30 = {instancePath:instancePath+"/facts/" + i0+"/field",schemaPath:"#/$defs/ProfileFact/properties/field/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data6.requested !== undefined){
let data8 = data6.requested;
const _errs25 = errors;
let valid6 = false;
const _errs26 = errors;
if(typeof data8 === "string"){
if(func1(data8) > 4096){
const err31 = {instancePath:instancePath+"/facts/" + i0+"/requested",schemaPath:"#/$defs/ProfileFact/properties/requested/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
if(func1(data8) < 1){
const err32 = {instancePath:instancePath+"/facts/" + i0+"/requested",schemaPath:"#/$defs/ProfileFact/properties/requested/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/facts/" + i0+"/requested",schemaPath:"#/$defs/ProfileFact/properties/requested/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
var _valid1 = _errs26 === errors;
valid6 = valid6 || _valid1;
const _errs28 = errors;
if(data8 !== null){
const err34 = {instancePath:instancePath+"/facts/" + i0+"/requested",schemaPath:"#/$defs/ProfileFact/properties/requested/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
var _valid1 = _errs28 === errors;
valid6 = valid6 || _valid1;
if(!valid6){
const err35 = {instancePath:instancePath+"/facts/" + i0+"/requested",schemaPath:"#/$defs/ProfileFact/properties/requested/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
else {
errors = _errs25;
if(vErrors !== null){
if(_errs25){
vErrors.length = _errs25;
}
else {
vErrors = null;
}
}
}
}
if(data6.observed !== undefined){
let data9 = data6.observed;
const _errs31 = errors;
let valid7 = false;
const _errs32 = errors;
if(typeof data9 === "string"){
if(func1(data9) > 4096){
const err36 = {instancePath:instancePath+"/facts/" + i0+"/observed",schemaPath:"#/$defs/ProfileFact/properties/observed/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
if(func1(data9) < 1){
const err37 = {instancePath:instancePath+"/facts/" + i0+"/observed",schemaPath:"#/$defs/ProfileFact/properties/observed/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
else {
const err38 = {instancePath:instancePath+"/facts/" + i0+"/observed",schemaPath:"#/$defs/ProfileFact/properties/observed/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
var _valid2 = _errs32 === errors;
valid7 = valid7 || _valid2;
const _errs34 = errors;
if(data9 !== null){
const err39 = {instancePath:instancePath+"/facts/" + i0+"/observed",schemaPath:"#/$defs/ProfileFact/properties/observed/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
var _valid2 = _errs34 === errors;
valid7 = valid7 || _valid2;
if(!valid7){
const err40 = {instancePath:instancePath+"/facts/" + i0+"/observed",schemaPath:"#/$defs/ProfileFact/properties/observed/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
else {
errors = _errs31;
if(vErrors !== null){
if(_errs31){
vErrors.length = _errs31;
}
else {
vErrors = null;
}
}
}
}
if(data6.applied !== undefined){
let data10 = data6.applied;
const _errs37 = errors;
let valid8 = false;
const _errs38 = errors;
if(typeof data10 === "string"){
if(func1(data10) > 4096){
const err41 = {instancePath:instancePath+"/facts/" + i0+"/applied",schemaPath:"#/$defs/ProfileFact/properties/applied/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
if(func1(data10) < 1){
const err42 = {instancePath:instancePath+"/facts/" + i0+"/applied",schemaPath:"#/$defs/ProfileFact/properties/applied/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
else {
const err43 = {instancePath:instancePath+"/facts/" + i0+"/applied",schemaPath:"#/$defs/ProfileFact/properties/applied/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
var _valid3 = _errs38 === errors;
valid8 = valid8 || _valid3;
const _errs40 = errors;
if(data10 !== null){
const err44 = {instancePath:instancePath+"/facts/" + i0+"/applied",schemaPath:"#/$defs/ProfileFact/properties/applied/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
var _valid3 = _errs40 === errors;
valid8 = valid8 || _valid3;
if(!valid8){
const err45 = {instancePath:instancePath+"/facts/" + i0+"/applied",schemaPath:"#/$defs/ProfileFact/properties/applied/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
else {
errors = _errs37;
if(vErrors !== null){
if(_errs37){
vErrors.length = _errs37;
}
else {
vErrors = null;
}
}
}
}
if(data6.unknown !== undefined){
if(typeof data6.unknown !== "boolean"){
const err46 = {instancePath:instancePath+"/facts/" + i0+"/unknown",schemaPath:"#/$defs/ProfileFact/properties/unknown/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
}
if(data6.evidenceRefs !== undefined){
let data12 = data6.evidenceRefs;
if(Array.isArray(data12)){
const len1 = data12.length;
for(let i1=0; i1<len1; i1++){
let data13 = data12[i1];
if(typeof data13 === "string"){
if(func1(data13) > 4096){
const err47 = {instancePath:instancePath+"/facts/" + i0+"/evidenceRefs/" + i1,schemaPath:"#/$defs/ProfileFact/properties/evidenceRefs/items/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
if(func1(data13) < 1){
const err48 = {instancePath:instancePath+"/facts/" + i0+"/evidenceRefs/" + i1,schemaPath:"#/$defs/ProfileFact/properties/evidenceRefs/items/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
}
else {
const err49 = {instancePath:instancePath+"/facts/" + i0+"/evidenceRefs/" + i1,schemaPath:"#/$defs/ProfileFact/properties/evidenceRefs/items/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
}
}
else {
const err50 = {instancePath:instancePath+"/facts/" + i0+"/evidenceRefs",schemaPath:"#/$defs/ProfileFact/properties/evidenceRefs/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
}
}
else {
const err51 = {instancePath:instancePath+"/facts/" + i0,schemaPath:"#/$defs/ProfileFact/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
}
else {
const err52 = {instancePath:instancePath+"/facts",schemaPath:"#/properties/facts/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
}
if(data.capabilityEvidenceRefs !== undefined){
let data14 = data.capabilityEvidenceRefs;
if(Array.isArray(data14)){
const len2 = data14.length;
for(let i2=0; i2<len2; i2++){
let data15 = data14[i2];
if(typeof data15 === "string"){
if(func1(data15) > 4096){
const err53 = {instancePath:instancePath+"/capabilityEvidenceRefs/" + i2,schemaPath:"#/properties/capabilityEvidenceRefs/items/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
if(func1(data15) < 1){
const err54 = {instancePath:instancePath+"/capabilityEvidenceRefs/" + i2,schemaPath:"#/properties/capabilityEvidenceRefs/items/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
}
else {
const err55 = {instancePath:instancePath+"/capabilityEvidenceRefs/" + i2,schemaPath:"#/properties/capabilityEvidenceRefs/items/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
}
}
else {
const err56 = {instancePath:instancePath+"/capabilityEvidenceRefs",schemaPath:"#/properties/capabilityEvidenceRefs/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
}
}
else {
const err57 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err57];
}
else {
vErrors.push(err57);
}
errors++;
}
validate40.errors = vErrors;
return errors === 0;
}
validate40.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema62 = {"type":"object","properties":{"workspaceId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"executionContextId":{"type":"string","format":"uuid"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"pathIdentityDigest":{"$ref":"#/$defs/Digest"},"repository":{"type":"string","minLength":1,"maxLength":4096},"canonicalPath":{"type":"string","minLength":1,"maxLength":4096},"actualCwd":{"type":"string","minLength":1,"maxLength":4096},"baseRevision":{"type":"string","minLength":1,"maxLength":4096},"inputDigest":{"$ref":"#/$defs/Digest"},"state":{"type":"string","enum":["REQUESTED","READY","OCCUPIED","STOP_UNCONFIRMED","RELEASED"]},"entityRevision":{"$ref":"#/$defs/Seq"}},"required":["workspaceId","hostId","attemptId","executionContextId","bindingGeneration","pathIdentityDigest","repository","canonicalPath","actualCwd","baseRevision","inputDigest","state","entityRevision"],"additionalProperties":true,"description":"Authorized readers only; inputDigest includes approved dirty and untracked input, not merely HEAD."};

function validate42(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate42.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.workspaceId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workspaceId"},message:"must have required property '"+"workspaceId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.hostId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostId"},message:"must have required property '"+"hostId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.attemptId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "attemptId"},message:"must have required property '"+"attemptId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.executionContextId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "executionContextId"},message:"must have required property '"+"executionContextId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.bindingGeneration === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingGeneration"},message:"must have required property '"+"bindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.pathIdentityDigest === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "pathIdentityDigest"},message:"must have required property '"+"pathIdentityDigest"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.repository === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "repository"},message:"must have required property '"+"repository"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.canonicalPath === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "canonicalPath"},message:"must have required property '"+"canonicalPath"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.actualCwd === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "actualCwd"},message:"must have required property '"+"actualCwd"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.baseRevision === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "baseRevision"},message:"must have required property '"+"baseRevision"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.inputDigest === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "inputDigest"},message:"must have required property '"+"inputDigest"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.state === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "state"},message:"must have required property '"+"state"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.entityRevision === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.workspaceId !== undefined){
let data0 = data.workspaceId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err13 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.hostId !== undefined){
let data1 = data.hostId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err15 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.attemptId !== undefined){
let data2 = data.attemptId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err17 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.executionContextId !== undefined){
let data3 = data.executionContextId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err19 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.bindingGeneration !== undefined){
let data4 = data.bindingGeneration;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err21 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
else {
const err22 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.pathIdentityDigest !== undefined){
let data5 = data.pathIdentityDigest;
if(typeof data5 === "string"){
if(!pattern4.test(data5)){
const err23 = {instancePath:instancePath+"/pathIdentityDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
else {
const err24 = {instancePath:instancePath+"/pathIdentityDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
if(data.repository !== undefined){
let data6 = data.repository;
if(typeof data6 === "string"){
if(func1(data6) > 4096){
const err25 = {instancePath:instancePath+"/repository",schemaPath:"#/properties/repository/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(func1(data6) < 1){
const err26 = {instancePath:instancePath+"/repository",schemaPath:"#/properties/repository/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
else {
const err27 = {instancePath:instancePath+"/repository",schemaPath:"#/properties/repository/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
if(data.canonicalPath !== undefined){
let data7 = data.canonicalPath;
if(typeof data7 === "string"){
if(func1(data7) > 4096){
const err28 = {instancePath:instancePath+"/canonicalPath",schemaPath:"#/properties/canonicalPath/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
if(func1(data7) < 1){
const err29 = {instancePath:instancePath+"/canonicalPath",schemaPath:"#/properties/canonicalPath/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
else {
const err30 = {instancePath:instancePath+"/canonicalPath",schemaPath:"#/properties/canonicalPath/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.actualCwd !== undefined){
let data8 = data.actualCwd;
if(typeof data8 === "string"){
if(func1(data8) > 4096){
const err31 = {instancePath:instancePath+"/actualCwd",schemaPath:"#/properties/actualCwd/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
if(func1(data8) < 1){
const err32 = {instancePath:instancePath+"/actualCwd",schemaPath:"#/properties/actualCwd/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/actualCwd",schemaPath:"#/properties/actualCwd/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
if(data.baseRevision !== undefined){
let data9 = data.baseRevision;
if(typeof data9 === "string"){
if(func1(data9) > 4096){
const err34 = {instancePath:instancePath+"/baseRevision",schemaPath:"#/properties/baseRevision/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
if(func1(data9) < 1){
const err35 = {instancePath:instancePath+"/baseRevision",schemaPath:"#/properties/baseRevision/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
}
else {
const err36 = {instancePath:instancePath+"/baseRevision",schemaPath:"#/properties/baseRevision/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
if(data.inputDigest !== undefined){
let data10 = data.inputDigest;
if(typeof data10 === "string"){
if(!pattern4.test(data10)){
const err37 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
else {
const err38 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
if(data.state !== undefined){
let data11 = data.state;
if(typeof data11 !== "string"){
const err39 = {instancePath:instancePath+"/state",schemaPath:"#/properties/state/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
if(!(((((data11 === "REQUESTED") || (data11 === "READY")) || (data11 === "OCCUPIED")) || (data11 === "STOP_UNCONFIRMED")) || (data11 === "RELEASED"))){
const err40 = {instancePath:instancePath+"/state",schemaPath:"#/properties/state/enum",keyword:"enum",params:{allowedValues: schema62.properties.state.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
}
if(data.entityRevision !== undefined){
let data12 = data.entityRevision;
if(typeof data12 === "string"){
if(!pattern5.test(data12)){
const err41 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
}
else {
const err42 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
}
else {
const err43 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
validate42.errors = vErrors;
return errors === 0;
}
validate42.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema67 = {"type":"object","properties":{"queueItemId":{"type":"string","format":"uuid"},"logicalMessageId":{"type":"string","format":"uuid"},"messageId":{"type":"string","format":"uuid"},"messageRevision":{"$ref":"#/$defs/Seq"},"queueRevision":{"$ref":"#/$defs/Seq"},"mailboxSeq":{"$ref":"#/$defs/Seq"},"dispatchId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"queueState":{"type":"string","enum":["QUEUED","CLAIMED","SETTLED","WITHDRAWN","EXPIRED"]},"requestedMode":{"type":"string","enum":["NEXT_SAFE_BOUNDARY","STEER_PREFERRED","STEER_REQUIRED"],"description":"Requested delivery path policy: NEXT_SAFE_BOUNDARY, STEER_PREFERRED, or STEER_REQUIRED. This is not the acceptanceMode; actualPath and native/business evidence are separately observed."},"actualPath":{"anyOf":[{"type":"string","enum":["NEXT_TURN","STEER"]},{"type":"null"}]},"targetTurnId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"businessRejectionReason":{"type":"string","enum":["ARTIFACT_FILE_MISSING","MANIFEST_INCOMPLETE","ARTIFACT_BUDGET_EXCEEDED"],"description":"Host-observed cause of business rejection. Omitted when no supported cause was recorded."},"fallbackReason":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"nativeEvidence":{"anyOf":[{"type":"string","enum":["NATIVE_ACK","WRITTEN","REFUSED","UNKNOWN"]},{"type":"null"}]},"businessAcceptance":{"type":"string","enum":["PENDING","ACCEPTED","REJECTED"]},"acceptanceReceipt":{"anyOf":[{"$ref":"#/$defs/AcceptanceReceipt"},{"type":"null"}]},"acceptanceMode":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_TWO_TURN"],"description":"Frozen task-acceptance evidence mode: TOOL_ACK, BOUNDARY_MANIFEST, or RESTRICTED_TWO_TURN. RESTRICTED_TWO_TURN corresponds to receipt source RESTRICTED_RECEIVE_TURN. Independent of requestedMode."},"evidenceRef":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"observedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"dispatchPhase":{"type":"string","enum":["NOT_CLAIMED","CLAIMED","SEND_STARTED","EVIDENCE_RECORDED"]},"sendStartedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]}},"dependentSchemas":{"businessRejectionReason":{"properties":{"businessAcceptance":{"const":"REJECTED"}}}},"required":["queueItemId","logicalMessageId","messageId","messageRevision","queueRevision","mailboxSeq","dispatchId","queueState","requestedMode","actualPath","targetTurnId","fallbackReason","nativeEvidence","businessAcceptance","acceptanceReceipt","acceptanceMode","evidenceRef","observedAt","dispatchPhase","sendStartedAt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"}},"required":["businessAcceptance"]},"then":{"properties":{"acceptanceReceipt":{"$ref":"#/$defs/AcceptanceReceipt"},"dispatchPhase":{"enum":["SEND_STARTED","EVIDENCE_RECORDED"]},"dispatchId":{"type":"string","format":"uuid"}}},"else":{"properties":{"acceptanceReceipt":{"type":"null"}}}},{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"},"acceptanceMode":{"const":"TOOL_ACK"}},"required":["businessAcceptance","acceptanceMode"]},"then":{"properties":{"acceptanceReceipt":{"type":"object","properties":{"source":{"const":"TOOL_ACK"}},"required":["source"]}}}},{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"},"acceptanceMode":{"const":"BOUNDARY_MANIFEST"}},"required":["businessAcceptance","acceptanceMode"]},"then":{"properties":{"acceptanceReceipt":{"type":"object","properties":{"source":{"const":"BOUNDARY_MANIFEST"}},"required":["source"]}}}},{"if":{"properties":{"businessAcceptance":{"const":"ACCEPTED"},"acceptanceMode":{"const":"RESTRICTED_TWO_TURN"}},"required":["businessAcceptance","acceptanceMode"]},"then":{"properties":{"acceptanceReceipt":{"type":"object","properties":{"source":{"const":"RESTRICTED_RECEIVE_TURN"}},"required":["source"]}}}},{"if":{"properties":{"dispatchPhase":{"enum":["NOT_CLAIMED","CLAIMED"]}},"required":["dispatchPhase"]},"then":{"properties":{"sendStartedAt":{"type":"null"},"nativeEvidence":{"type":"null"}}},"else":{"properties":{"sendStartedAt":{"type":"string","format":"date-time"}}}},{"if":{"properties":{"dispatchPhase":{"const":"SEND_STARTED"}},"required":["dispatchPhase"]},"then":{"properties":{"nativeEvidence":{"type":"null"}}}},{"if":{"properties":{"dispatchPhase":{"const":"EVIDENCE_RECORDED"}},"required":["dispatchPhase"]},"then":{"properties":{"nativeEvidence":{"type":"string","enum":["NATIVE_ACK","WRITTEN","REFUSED","UNKNOWN"]}}}}]};

function validate44(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate44.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.businessAcceptance === undefined) && (missing0 = "businessAcceptance")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.businessAcceptance !== undefined){
if("ACCEPTED" !== data.businessAcceptance){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.acceptanceReceipt !== undefined){
if(!(validate33(data.acceptanceReceipt, {instancePath:instancePath+"/acceptanceReceipt",parentData:data,parentDataProperty:"acceptanceReceipt",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate33.errors : vErrors.concat(validate33.errors);
errors = vErrors.length;
}
}
if(data.dispatchPhase !== undefined){
let data2 = data.dispatchPhase;
if(!((data2 === "SEND_STARTED") || (data2 === "EVIDENCE_RECORDED"))){
const err2 = {instancePath:instancePath+"/dispatchPhase",schemaPath:"#/allOf/0/then/properties/dispatchPhase/enum",keyword:"enum",params:{allowedValues: schema67.allOf[0].then.properties.dispatchPhase.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
}
if(data.dispatchId !== undefined){
let data3 = data.dispatchId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err3 = {instancePath:instancePath+"/dispatchId",schemaPath:"#/allOf/0/then/properties/dispatchId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
else {
const err4 = {instancePath:instancePath+"/dispatchId",schemaPath:"#/allOf/0/then/properties/dispatchId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.acceptanceReceipt = true;
props0.dispatchPhase = true;
props0.dispatchId = true;
props0.businessAcceptance = true;
}
ifClause0 = "then";
}
else {
const _errs10 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.acceptanceReceipt !== undefined){
if(data.acceptanceReceipt !== null){
const err5 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/allOf/0/else/properties/acceptanceReceipt/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
}
var _valid0 = _errs10 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.acceptanceReceipt = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err6 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
const _errs14 = errors;
let valid5 = true;
const _errs15 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing1;
if(((data.businessAcceptance === undefined) && (missing1 = "businessAcceptance")) || ((data.acceptanceMode === undefined) && (missing1 = "acceptanceMode"))){
const err7 = {};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
else {
if(data.businessAcceptance !== undefined){
const _errs16 = errors;
if("ACCEPTED" !== data.businessAcceptance){
const err8 = {};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
var valid6 = _errs16 === errors;
}
else {
var valid6 = true;
}
if(valid6){
if(data.acceptanceMode !== undefined){
const _errs17 = errors;
if("TOOL_ACK" !== data.acceptanceMode){
const err9 = {};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
var valid6 = _errs17 === errors;
}
else {
var valid6 = true;
}
}
}
}
var _valid1 = _errs15 === errors;
errors = _errs14;
if(vErrors !== null){
if(_errs14){
vErrors.length = _errs14;
}
else {
vErrors = null;
}
}
if(_valid1){
const _errs18 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.acceptanceReceipt !== undefined){
let data7 = data.acceptanceReceipt;
if(data7 && typeof data7 == "object" && !Array.isArray(data7)){
if(data7.source === undefined){
const err10 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/allOf/1/then/properties/acceptanceReceipt/required",keyword:"required",params:{missingProperty: "source"},message:"must have required property '"+"source"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data7.source !== undefined){
if("TOOL_ACK" !== data7.source){
const err11 = {instancePath:instancePath+"/acceptanceReceipt/source",schemaPath:"#/allOf/1/then/properties/acceptanceReceipt/properties/source/const",keyword:"const",params:{allowedValue: "TOOL_ACK"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
}
else {
const err12 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/allOf/1/then/properties/acceptanceReceipt/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
}
var _valid1 = _errs18 === errors;
valid5 = _valid1;
if(valid5){
var props1 = {};
props1.acceptanceReceipt = true;
props1.businessAcceptance = true;
props1.acceptanceMode = true;
}
}
if(!valid5){
const err13 = {instancePath,schemaPath:"#/allOf/1/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(props0 !== true && props1 !== undefined){
if(props1 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props1);
}
}
const _errs23 = errors;
let valid9 = true;
const _errs24 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing2;
if(((data.businessAcceptance === undefined) && (missing2 = "businessAcceptance")) || ((data.acceptanceMode === undefined) && (missing2 = "acceptanceMode"))){
const err14 = {};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
else {
if(data.businessAcceptance !== undefined){
const _errs25 = errors;
if("ACCEPTED" !== data.businessAcceptance){
const err15 = {};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
var valid10 = _errs25 === errors;
}
else {
var valid10 = true;
}
if(valid10){
if(data.acceptanceMode !== undefined){
const _errs26 = errors;
if("BOUNDARY_MANIFEST" !== data.acceptanceMode){
const err16 = {};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
var valid10 = _errs26 === errors;
}
else {
var valid10 = true;
}
}
}
}
var _valid2 = _errs24 === errors;
errors = _errs23;
if(vErrors !== null){
if(_errs23){
vErrors.length = _errs23;
}
else {
vErrors = null;
}
}
if(_valid2){
const _errs27 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.acceptanceReceipt !== undefined){
let data11 = data.acceptanceReceipt;
if(data11 && typeof data11 == "object" && !Array.isArray(data11)){
if(data11.source === undefined){
const err17 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/allOf/2/then/properties/acceptanceReceipt/required",keyword:"required",params:{missingProperty: "source"},message:"must have required property '"+"source"+"'"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(data11.source !== undefined){
if("BOUNDARY_MANIFEST" !== data11.source){
const err18 = {instancePath:instancePath+"/acceptanceReceipt/source",schemaPath:"#/allOf/2/then/properties/acceptanceReceipt/properties/source/const",keyword:"const",params:{allowedValue: "BOUNDARY_MANIFEST"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
}
else {
const err19 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/allOf/2/then/properties/acceptanceReceipt/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
}
var _valid2 = _errs27 === errors;
valid9 = _valid2;
if(valid9){
var props2 = {};
props2.acceptanceReceipt = true;
props2.businessAcceptance = true;
props2.acceptanceMode = true;
}
}
if(!valid9){
const err20 = {instancePath,schemaPath:"#/allOf/2/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(props0 !== true && props2 !== undefined){
if(props2 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props2);
}
}
const _errs32 = errors;
let valid13 = true;
const _errs33 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing3;
if(((data.businessAcceptance === undefined) && (missing3 = "businessAcceptance")) || ((data.acceptanceMode === undefined) && (missing3 = "acceptanceMode"))){
const err21 = {};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
else {
if(data.businessAcceptance !== undefined){
const _errs34 = errors;
if("ACCEPTED" !== data.businessAcceptance){
const err22 = {};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
var valid14 = _errs34 === errors;
}
else {
var valid14 = true;
}
if(valid14){
if(data.acceptanceMode !== undefined){
const _errs35 = errors;
if("RESTRICTED_TWO_TURN" !== data.acceptanceMode){
const err23 = {};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
var valid14 = _errs35 === errors;
}
else {
var valid14 = true;
}
}
}
}
var _valid3 = _errs33 === errors;
errors = _errs32;
if(vErrors !== null){
if(_errs32){
vErrors.length = _errs32;
}
else {
vErrors = null;
}
}
if(_valid3){
const _errs36 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.acceptanceReceipt !== undefined){
let data15 = data.acceptanceReceipt;
if(data15 && typeof data15 == "object" && !Array.isArray(data15)){
if(data15.source === undefined){
const err24 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/allOf/3/then/properties/acceptanceReceipt/required",keyword:"required",params:{missingProperty: "source"},message:"must have required property '"+"source"+"'"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(data15.source !== undefined){
if("RESTRICTED_RECEIVE_TURN" !== data15.source){
const err25 = {instancePath:instancePath+"/acceptanceReceipt/source",schemaPath:"#/allOf/3/then/properties/acceptanceReceipt/properties/source/const",keyword:"const",params:{allowedValue: "RESTRICTED_RECEIVE_TURN"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
}
else {
const err26 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/allOf/3/then/properties/acceptanceReceipt/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
}
var _valid3 = _errs36 === errors;
valid13 = _valid3;
if(valid13){
var props3 = {};
props3.acceptanceReceipt = true;
props3.businessAcceptance = true;
props3.acceptanceMode = true;
}
}
if(!valid13){
const err27 = {instancePath,schemaPath:"#/allOf/3/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
if(props0 !== true && props3 !== undefined){
if(props3 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props3);
}
}
const _errs41 = errors;
let valid17 = true;
const _errs42 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing4;
if((data.dispatchPhase === undefined) && (missing4 = "dispatchPhase")){
const err28 = {};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
else {
if(data.dispatchPhase !== undefined){
let data17 = data.dispatchPhase;
if(!((data17 === "NOT_CLAIMED") || (data17 === "CLAIMED"))){
const err29 = {};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
}
}
var _valid4 = _errs42 === errors;
errors = _errs41;
if(vErrors !== null){
if(_errs41){
vErrors.length = _errs41;
}
else {
vErrors = null;
}
}
let ifClause1;
if(_valid4){
const _errs44 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.sendStartedAt !== undefined){
if(data.sendStartedAt !== null){
const err30 = {instancePath:instancePath+"/sendStartedAt",schemaPath:"#/allOf/4/then/properties/sendStartedAt/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.nativeEvidence !== undefined){
if(data.nativeEvidence !== null){
const err31 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/allOf/4/then/properties/nativeEvidence/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
}
var _valid4 = _errs44 === errors;
valid17 = _valid4;
if(valid17){
var props4 = {};
props4.sendStartedAt = true;
props4.nativeEvidence = true;
props4.dispatchPhase = true;
}
ifClause1 = "then";
}
else {
const _errs49 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.sendStartedAt !== undefined){
let data20 = data.sendStartedAt;
if(typeof data20 === "string"){
if(!(formats8.validate(data20))){
const err32 = {instancePath:instancePath+"/sendStartedAt",schemaPath:"#/allOf/4/else/properties/sendStartedAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/sendStartedAt",schemaPath:"#/allOf/4/else/properties/sendStartedAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
}
var _valid4 = _errs49 === errors;
valid17 = _valid4;
if(valid17){
if(props4 !== true){
props4 = props4 || {};
props4.sendStartedAt = true;
}
}
ifClause1 = "else";
}
if(!valid17){
const err34 = {instancePath,schemaPath:"#/allOf/4/if",keyword:"if",params:{failingKeyword: ifClause1},message:"must match \""+ifClause1+"\" schema"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
if(props0 !== true && props4 !== undefined){
if(props4 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props4);
}
}
const _errs53 = errors;
let valid21 = true;
const _errs54 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing5;
if((data.dispatchPhase === undefined) && (missing5 = "dispatchPhase")){
const err35 = {};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
else {
if(data.dispatchPhase !== undefined){
if("SEND_STARTED" !== data.dispatchPhase){
const err36 = {};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
}
}
var _valid5 = _errs54 === errors;
errors = _errs53;
if(vErrors !== null){
if(_errs53){
vErrors.length = _errs53;
}
else {
vErrors = null;
}
}
if(_valid5){
const _errs56 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.nativeEvidence !== undefined){
if(data.nativeEvidence !== null){
const err37 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/allOf/5/then/properties/nativeEvidence/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
}
var _valid5 = _errs56 === errors;
valid21 = _valid5;
if(valid21){
var props5 = {};
props5.nativeEvidence = true;
props5.dispatchPhase = true;
}
}
if(!valid21){
const err38 = {instancePath,schemaPath:"#/allOf/5/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
if(props0 !== true && props5 !== undefined){
if(props5 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props5);
}
}
const _errs60 = errors;
let valid24 = true;
const _errs61 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing6;
if((data.dispatchPhase === undefined) && (missing6 = "dispatchPhase")){
const err39 = {};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
else {
if(data.dispatchPhase !== undefined){
if("EVIDENCE_RECORDED" !== data.dispatchPhase){
const err40 = {};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
}
}
}
var _valid6 = _errs61 === errors;
errors = _errs60;
if(vErrors !== null){
if(_errs60){
vErrors.length = _errs60;
}
else {
vErrors = null;
}
}
if(_valid6){
const _errs63 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.nativeEvidence !== undefined){
let data24 = data.nativeEvidence;
if(typeof data24 !== "string"){
const err41 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/allOf/6/then/properties/nativeEvidence/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
if(!((((data24 === "NATIVE_ACK") || (data24 === "WRITTEN")) || (data24 === "REFUSED")) || (data24 === "UNKNOWN"))){
const err42 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/allOf/6/then/properties/nativeEvidence/enum",keyword:"enum",params:{allowedValues: schema67.allOf[6].then.properties.nativeEvidence.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
}
var _valid6 = _errs63 === errors;
valid24 = _valid6;
if(valid24){
var props6 = {};
props6.nativeEvidence = true;
props6.dispatchPhase = true;
}
}
if(!valid24){
const err43 = {instancePath,schemaPath:"#/allOf/6/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
if(props0 !== true && props6 !== undefined){
if(props6 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props6);
}
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.queueItemId === undefined){
const err44 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "queueItemId"},message:"must have required property '"+"queueItemId"+"'"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
if(data.logicalMessageId === undefined){
const err45 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "logicalMessageId"},message:"must have required property '"+"logicalMessageId"+"'"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
if(data.messageId === undefined){
const err46 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "messageId"},message:"must have required property '"+"messageId"+"'"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
if(data.messageRevision === undefined){
const err47 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "messageRevision"},message:"must have required property '"+"messageRevision"+"'"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
if(data.queueRevision === undefined){
const err48 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "queueRevision"},message:"must have required property '"+"queueRevision"+"'"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
if(data.mailboxSeq === undefined){
const err49 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "mailboxSeq"},message:"must have required property '"+"mailboxSeq"+"'"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
if(data.dispatchId === undefined){
const err50 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "dispatchId"},message:"must have required property '"+"dispatchId"+"'"};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
if(data.queueState === undefined){
const err51 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "queueState"},message:"must have required property '"+"queueState"+"'"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
if(data.requestedMode === undefined){
const err52 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "requestedMode"},message:"must have required property '"+"requestedMode"+"'"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
if(data.actualPath === undefined){
const err53 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "actualPath"},message:"must have required property '"+"actualPath"+"'"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
if(data.targetTurnId === undefined){
const err54 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "targetTurnId"},message:"must have required property '"+"targetTurnId"+"'"};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
if(data.fallbackReason === undefined){
const err55 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "fallbackReason"},message:"must have required property '"+"fallbackReason"+"'"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
if(data.nativeEvidence === undefined){
const err56 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "nativeEvidence"},message:"must have required property '"+"nativeEvidence"+"'"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
if(data.businessAcceptance === undefined){
const err57 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "businessAcceptance"},message:"must have required property '"+"businessAcceptance"+"'"};
if(vErrors === null){
vErrors = [err57];
}
else {
vErrors.push(err57);
}
errors++;
}
if(data.acceptanceReceipt === undefined){
const err58 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceReceipt"},message:"must have required property '"+"acceptanceReceipt"+"'"};
if(vErrors === null){
vErrors = [err58];
}
else {
vErrors.push(err58);
}
errors++;
}
if(data.acceptanceMode === undefined){
const err59 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceMode"},message:"must have required property '"+"acceptanceMode"+"'"};
if(vErrors === null){
vErrors = [err59];
}
else {
vErrors.push(err59);
}
errors++;
}
if(data.evidenceRef === undefined){
const err60 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "evidenceRef"},message:"must have required property '"+"evidenceRef"+"'"};
if(vErrors === null){
vErrors = [err60];
}
else {
vErrors.push(err60);
}
errors++;
}
if(data.observedAt === undefined){
const err61 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "observedAt"},message:"must have required property '"+"observedAt"+"'"};
if(vErrors === null){
vErrors = [err61];
}
else {
vErrors.push(err61);
}
errors++;
}
if(data.dispatchPhase === undefined){
const err62 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "dispatchPhase"},message:"must have required property '"+"dispatchPhase"+"'"};
if(vErrors === null){
vErrors = [err62];
}
else {
vErrors.push(err62);
}
errors++;
}
if(data.sendStartedAt === undefined){
const err63 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "sendStartedAt"},message:"must have required property '"+"sendStartedAt"+"'"};
if(vErrors === null){
vErrors = [err63];
}
else {
vErrors.push(err63);
}
errors++;
}
if(data.queueItemId !== undefined){
let data25 = data.queueItemId;
if(typeof data25 === "string"){
if(!(formats0.test(data25))){
const err64 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/properties/queueItemId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err64];
}
else {
vErrors.push(err64);
}
errors++;
}
}
else {
const err65 = {instancePath:instancePath+"/queueItemId",schemaPath:"#/properties/queueItemId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err65];
}
else {
vErrors.push(err65);
}
errors++;
}
}
if(data.logicalMessageId !== undefined){
let data26 = data.logicalMessageId;
if(typeof data26 === "string"){
if(!(formats0.test(data26))){
const err66 = {instancePath:instancePath+"/logicalMessageId",schemaPath:"#/properties/logicalMessageId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err66];
}
else {
vErrors.push(err66);
}
errors++;
}
}
else {
const err67 = {instancePath:instancePath+"/logicalMessageId",schemaPath:"#/properties/logicalMessageId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err67];
}
else {
vErrors.push(err67);
}
errors++;
}
}
if(data.messageId !== undefined){
let data27 = data.messageId;
if(typeof data27 === "string"){
if(!(formats0.test(data27))){
const err68 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err68];
}
else {
vErrors.push(err68);
}
errors++;
}
}
else {
const err69 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err69];
}
else {
vErrors.push(err69);
}
errors++;
}
}
if(data.messageRevision !== undefined){
let data28 = data.messageRevision;
if(typeof data28 === "string"){
if(!pattern5.test(data28)){
const err70 = {instancePath:instancePath+"/messageRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err70];
}
else {
vErrors.push(err70);
}
errors++;
}
}
else {
const err71 = {instancePath:instancePath+"/messageRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err71];
}
else {
vErrors.push(err71);
}
errors++;
}
}
if(data.queueRevision !== undefined){
let data29 = data.queueRevision;
if(typeof data29 === "string"){
if(!pattern5.test(data29)){
const err72 = {instancePath:instancePath+"/queueRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err72];
}
else {
vErrors.push(err72);
}
errors++;
}
}
else {
const err73 = {instancePath:instancePath+"/queueRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err73];
}
else {
vErrors.push(err73);
}
errors++;
}
}
if(data.mailboxSeq !== undefined){
let data30 = data.mailboxSeq;
if(typeof data30 === "string"){
if(!pattern5.test(data30)){
const err74 = {instancePath:instancePath+"/mailboxSeq",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err74];
}
else {
vErrors.push(err74);
}
errors++;
}
}
else {
const err75 = {instancePath:instancePath+"/mailboxSeq",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err75];
}
else {
vErrors.push(err75);
}
errors++;
}
}
if(data.dispatchId !== undefined){
let data31 = data.dispatchId;
const _errs83 = errors;
let valid31 = false;
const _errs84 = errors;
if(typeof data31 === "string"){
if(!(formats0.test(data31))){
const err76 = {instancePath:instancePath+"/dispatchId",schemaPath:"#/properties/dispatchId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err76];
}
else {
vErrors.push(err76);
}
errors++;
}
}
else {
const err77 = {instancePath:instancePath+"/dispatchId",schemaPath:"#/properties/dispatchId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err77];
}
else {
vErrors.push(err77);
}
errors++;
}
var _valid7 = _errs84 === errors;
valid31 = valid31 || _valid7;
const _errs86 = errors;
if(data31 !== null){
const err78 = {instancePath:instancePath+"/dispatchId",schemaPath:"#/properties/dispatchId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err78];
}
else {
vErrors.push(err78);
}
errors++;
}
var _valid7 = _errs86 === errors;
valid31 = valid31 || _valid7;
if(!valid31){
const err79 = {instancePath:instancePath+"/dispatchId",schemaPath:"#/properties/dispatchId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err79];
}
else {
vErrors.push(err79);
}
errors++;
}
else {
errors = _errs83;
if(vErrors !== null){
if(_errs83){
vErrors.length = _errs83;
}
else {
vErrors = null;
}
}
}
}
if(data.queueState !== undefined){
let data32 = data.queueState;
if(typeof data32 !== "string"){
const err80 = {instancePath:instancePath+"/queueState",schemaPath:"#/properties/queueState/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err80];
}
else {
vErrors.push(err80);
}
errors++;
}
if(!(((((data32 === "QUEUED") || (data32 === "CLAIMED")) || (data32 === "SETTLED")) || (data32 === "WITHDRAWN")) || (data32 === "EXPIRED"))){
const err81 = {instancePath:instancePath+"/queueState",schemaPath:"#/properties/queueState/enum",keyword:"enum",params:{allowedValues: schema67.properties.queueState.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err81];
}
else {
vErrors.push(err81);
}
errors++;
}
}
if(data.requestedMode !== undefined){
let data33 = data.requestedMode;
if(typeof data33 !== "string"){
const err82 = {instancePath:instancePath+"/requestedMode",schemaPath:"#/properties/requestedMode/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err82];
}
else {
vErrors.push(err82);
}
errors++;
}
if(!(((data33 === "NEXT_SAFE_BOUNDARY") || (data33 === "STEER_PREFERRED")) || (data33 === "STEER_REQUIRED"))){
const err83 = {instancePath:instancePath+"/requestedMode",schemaPath:"#/properties/requestedMode/enum",keyword:"enum",params:{allowedValues: schema67.properties.requestedMode.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err83];
}
else {
vErrors.push(err83);
}
errors++;
}
}
if(data.actualPath !== undefined){
let data34 = data.actualPath;
const _errs93 = errors;
let valid32 = false;
const _errs94 = errors;
if(typeof data34 !== "string"){
const err84 = {instancePath:instancePath+"/actualPath",schemaPath:"#/properties/actualPath/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err84];
}
else {
vErrors.push(err84);
}
errors++;
}
if(!((data34 === "NEXT_TURN") || (data34 === "STEER"))){
const err85 = {instancePath:instancePath+"/actualPath",schemaPath:"#/properties/actualPath/anyOf/0/enum",keyword:"enum",params:{allowedValues: schema67.properties.actualPath.anyOf[0].enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err85];
}
else {
vErrors.push(err85);
}
errors++;
}
var _valid8 = _errs94 === errors;
valid32 = valid32 || _valid8;
const _errs96 = errors;
if(data34 !== null){
const err86 = {instancePath:instancePath+"/actualPath",schemaPath:"#/properties/actualPath/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err86];
}
else {
vErrors.push(err86);
}
errors++;
}
var _valid8 = _errs96 === errors;
valid32 = valid32 || _valid8;
if(!valid32){
const err87 = {instancePath:instancePath+"/actualPath",schemaPath:"#/properties/actualPath/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err87];
}
else {
vErrors.push(err87);
}
errors++;
}
else {
errors = _errs93;
if(vErrors !== null){
if(_errs93){
vErrors.length = _errs93;
}
else {
vErrors = null;
}
}
}
}
if(data.targetTurnId !== undefined){
let data35 = data.targetTurnId;
const _errs99 = errors;
let valid33 = false;
const _errs100 = errors;
if(typeof data35 === "string"){
if(!(formats0.test(data35))){
const err88 = {instancePath:instancePath+"/targetTurnId",schemaPath:"#/properties/targetTurnId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err88];
}
else {
vErrors.push(err88);
}
errors++;
}
}
else {
const err89 = {instancePath:instancePath+"/targetTurnId",schemaPath:"#/properties/targetTurnId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err89];
}
else {
vErrors.push(err89);
}
errors++;
}
var _valid9 = _errs100 === errors;
valid33 = valid33 || _valid9;
const _errs102 = errors;
if(data35 !== null){
const err90 = {instancePath:instancePath+"/targetTurnId",schemaPath:"#/properties/targetTurnId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err90];
}
else {
vErrors.push(err90);
}
errors++;
}
var _valid9 = _errs102 === errors;
valid33 = valid33 || _valid9;
if(!valid33){
const err91 = {instancePath:instancePath+"/targetTurnId",schemaPath:"#/properties/targetTurnId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err91];
}
else {
vErrors.push(err91);
}
errors++;
}
else {
errors = _errs99;
if(vErrors !== null){
if(_errs99){
vErrors.length = _errs99;
}
else {
vErrors = null;
}
}
}
}
if(data.businessRejectionReason !== undefined){
let data36 = data.businessRejectionReason;
if(typeof data36 !== "string"){
const err92 = {instancePath:instancePath+"/businessRejectionReason",schemaPath:"#/properties/businessRejectionReason/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err92];
}
else {
vErrors.push(err92);
}
errors++;
}
if(!(((data36 === "ARTIFACT_FILE_MISSING") || (data36 === "MANIFEST_INCOMPLETE")) || (data36 === "ARTIFACT_BUDGET_EXCEEDED"))){
const err93 = {instancePath:instancePath+"/businessRejectionReason",schemaPath:"#/properties/businessRejectionReason/enum",keyword:"enum",params:{allowedValues: schema67.properties.businessRejectionReason.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err93];
}
else {
vErrors.push(err93);
}
errors++;
}
}
if(data.fallbackReason !== undefined){
let data37 = data.fallbackReason;
const _errs107 = errors;
let valid34 = false;
const _errs108 = errors;
if(typeof data37 === "string"){
if(func1(data37) > 4096){
const err94 = {instancePath:instancePath+"/fallbackReason",schemaPath:"#/properties/fallbackReason/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err94];
}
else {
vErrors.push(err94);
}
errors++;
}
if(func1(data37) < 1){
const err95 = {instancePath:instancePath+"/fallbackReason",schemaPath:"#/properties/fallbackReason/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err95];
}
else {
vErrors.push(err95);
}
errors++;
}
}
else {
const err96 = {instancePath:instancePath+"/fallbackReason",schemaPath:"#/properties/fallbackReason/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err96];
}
else {
vErrors.push(err96);
}
errors++;
}
var _valid10 = _errs108 === errors;
valid34 = valid34 || _valid10;
const _errs110 = errors;
if(data37 !== null){
const err97 = {instancePath:instancePath+"/fallbackReason",schemaPath:"#/properties/fallbackReason/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err97];
}
else {
vErrors.push(err97);
}
errors++;
}
var _valid10 = _errs110 === errors;
valid34 = valid34 || _valid10;
if(!valid34){
const err98 = {instancePath:instancePath+"/fallbackReason",schemaPath:"#/properties/fallbackReason/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err98];
}
else {
vErrors.push(err98);
}
errors++;
}
else {
errors = _errs107;
if(vErrors !== null){
if(_errs107){
vErrors.length = _errs107;
}
else {
vErrors = null;
}
}
}
}
if(data.nativeEvidence !== undefined){
let data38 = data.nativeEvidence;
const _errs113 = errors;
let valid35 = false;
const _errs114 = errors;
if(typeof data38 !== "string"){
const err99 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/properties/nativeEvidence/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err99];
}
else {
vErrors.push(err99);
}
errors++;
}
if(!((((data38 === "NATIVE_ACK") || (data38 === "WRITTEN")) || (data38 === "REFUSED")) || (data38 === "UNKNOWN"))){
const err100 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/properties/nativeEvidence/anyOf/0/enum",keyword:"enum",params:{allowedValues: schema67.properties.nativeEvidence.anyOf[0].enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err100];
}
else {
vErrors.push(err100);
}
errors++;
}
var _valid11 = _errs114 === errors;
valid35 = valid35 || _valid11;
const _errs116 = errors;
if(data38 !== null){
const err101 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/properties/nativeEvidence/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err101];
}
else {
vErrors.push(err101);
}
errors++;
}
var _valid11 = _errs116 === errors;
valid35 = valid35 || _valid11;
if(!valid35){
const err102 = {instancePath:instancePath+"/nativeEvidence",schemaPath:"#/properties/nativeEvidence/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err102];
}
else {
vErrors.push(err102);
}
errors++;
}
else {
errors = _errs113;
if(vErrors !== null){
if(_errs113){
vErrors.length = _errs113;
}
else {
vErrors = null;
}
}
}
}
if(data.businessAcceptance !== undefined){
let data39 = data.businessAcceptance;
if(typeof data39 !== "string"){
const err103 = {instancePath:instancePath+"/businessAcceptance",schemaPath:"#/properties/businessAcceptance/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err103];
}
else {
vErrors.push(err103);
}
errors++;
}
if(!(((data39 === "PENDING") || (data39 === "ACCEPTED")) || (data39 === "REJECTED"))){
const err104 = {instancePath:instancePath+"/businessAcceptance",schemaPath:"#/properties/businessAcceptance/enum",keyword:"enum",params:{allowedValues: schema67.properties.businessAcceptance.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err104];
}
else {
vErrors.push(err104);
}
errors++;
}
}
if(data.acceptanceReceipt !== undefined){
let data40 = data.acceptanceReceipt;
const _errs121 = errors;
let valid36 = false;
const _errs122 = errors;
if(!(validate33(data40, {instancePath:instancePath+"/acceptanceReceipt",parentData:data,parentDataProperty:"acceptanceReceipt",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate33.errors : vErrors.concat(validate33.errors);
errors = vErrors.length;
}
var _valid12 = _errs122 === errors;
valid36 = valid36 || _valid12;
const _errs123 = errors;
if(data40 !== null){
const err105 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/properties/acceptanceReceipt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err105];
}
else {
vErrors.push(err105);
}
errors++;
}
var _valid12 = _errs123 === errors;
valid36 = valid36 || _valid12;
if(!valid36){
const err106 = {instancePath:instancePath+"/acceptanceReceipt",schemaPath:"#/properties/acceptanceReceipt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err106];
}
else {
vErrors.push(err106);
}
errors++;
}
else {
errors = _errs121;
if(vErrors !== null){
if(_errs121){
vErrors.length = _errs121;
}
else {
vErrors = null;
}
}
}
}
if(data.acceptanceMode !== undefined){
let data41 = data.acceptanceMode;
if(typeof data41 !== "string"){
const err107 = {instancePath:instancePath+"/acceptanceMode",schemaPath:"#/properties/acceptanceMode/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err107];
}
else {
vErrors.push(err107);
}
errors++;
}
if(!(((data41 === "TOOL_ACK") || (data41 === "BOUNDARY_MANIFEST")) || (data41 === "RESTRICTED_TWO_TURN"))){
const err108 = {instancePath:instancePath+"/acceptanceMode",schemaPath:"#/properties/acceptanceMode/enum",keyword:"enum",params:{allowedValues: schema67.properties.acceptanceMode.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err108];
}
else {
vErrors.push(err108);
}
errors++;
}
}
if(data.evidenceRef !== undefined){
let data42 = data.evidenceRef;
const _errs128 = errors;
let valid37 = false;
const _errs129 = errors;
if(typeof data42 === "string"){
if(func1(data42) > 4096){
const err109 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err109];
}
else {
vErrors.push(err109);
}
errors++;
}
if(func1(data42) < 1){
const err110 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err110];
}
else {
vErrors.push(err110);
}
errors++;
}
}
else {
const err111 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err111];
}
else {
vErrors.push(err111);
}
errors++;
}
var _valid13 = _errs129 === errors;
valid37 = valid37 || _valid13;
const _errs131 = errors;
if(data42 !== null){
const err112 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err112];
}
else {
vErrors.push(err112);
}
errors++;
}
var _valid13 = _errs131 === errors;
valid37 = valid37 || _valid13;
if(!valid37){
const err113 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err113];
}
else {
vErrors.push(err113);
}
errors++;
}
else {
errors = _errs128;
if(vErrors !== null){
if(_errs128){
vErrors.length = _errs128;
}
else {
vErrors = null;
}
}
}
}
if(data.observedAt !== undefined){
let data43 = data.observedAt;
const _errs134 = errors;
let valid38 = false;
const _errs135 = errors;
if(typeof data43 === "string"){
if(!(formats8.validate(data43))){
const err114 = {instancePath:instancePath+"/observedAt",schemaPath:"#/properties/observedAt/anyOf/0/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err114];
}
else {
vErrors.push(err114);
}
errors++;
}
}
else {
const err115 = {instancePath:instancePath+"/observedAt",schemaPath:"#/properties/observedAt/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err115];
}
else {
vErrors.push(err115);
}
errors++;
}
var _valid14 = _errs135 === errors;
valid38 = valid38 || _valid14;
const _errs137 = errors;
if(data43 !== null){
const err116 = {instancePath:instancePath+"/observedAt",schemaPath:"#/properties/observedAt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err116];
}
else {
vErrors.push(err116);
}
errors++;
}
var _valid14 = _errs137 === errors;
valid38 = valid38 || _valid14;
if(!valid38){
const err117 = {instancePath:instancePath+"/observedAt",schemaPath:"#/properties/observedAt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err117];
}
else {
vErrors.push(err117);
}
errors++;
}
else {
errors = _errs134;
if(vErrors !== null){
if(_errs134){
vErrors.length = _errs134;
}
else {
vErrors = null;
}
}
}
}
if(data.dispatchPhase !== undefined){
let data44 = data.dispatchPhase;
if(typeof data44 !== "string"){
const err118 = {instancePath:instancePath+"/dispatchPhase",schemaPath:"#/properties/dispatchPhase/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err118];
}
else {
vErrors.push(err118);
}
errors++;
}
if(!((((data44 === "NOT_CLAIMED") || (data44 === "CLAIMED")) || (data44 === "SEND_STARTED")) || (data44 === "EVIDENCE_RECORDED"))){
const err119 = {instancePath:instancePath+"/dispatchPhase",schemaPath:"#/properties/dispatchPhase/enum",keyword:"enum",params:{allowedValues: schema67.properties.dispatchPhase.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err119];
}
else {
vErrors.push(err119);
}
errors++;
}
}
if(data.sendStartedAt !== undefined){
let data45 = data.sendStartedAt;
const _errs142 = errors;
let valid39 = false;
const _errs143 = errors;
if(typeof data45 === "string"){
if(!(formats8.validate(data45))){
const err120 = {instancePath:instancePath+"/sendStartedAt",schemaPath:"#/properties/sendStartedAt/anyOf/0/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err120];
}
else {
vErrors.push(err120);
}
errors++;
}
}
else {
const err121 = {instancePath:instancePath+"/sendStartedAt",schemaPath:"#/properties/sendStartedAt/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err121];
}
else {
vErrors.push(err121);
}
errors++;
}
var _valid15 = _errs143 === errors;
valid39 = valid39 || _valid15;
const _errs145 = errors;
if(data45 !== null){
const err122 = {instancePath:instancePath+"/sendStartedAt",schemaPath:"#/properties/sendStartedAt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err122];
}
else {
vErrors.push(err122);
}
errors++;
}
var _valid15 = _errs145 === errors;
valid39 = valid39 || _valid15;
if(!valid39){
const err123 = {instancePath:instancePath+"/sendStartedAt",schemaPath:"#/properties/sendStartedAt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err123];
}
else {
vErrors.push(err123);
}
errors++;
}
else {
errors = _errs142;
if(vErrors !== null){
if(_errs142){
vErrors.length = _errs142;
}
else {
vErrors = null;
}
}
}
}
if(data.businessRejectionReason !== undefined){
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.businessAcceptance !== undefined){
if("REJECTED" !== data.businessAcceptance){
const err124 = {instancePath:instancePath+"/businessAcceptance",schemaPath:"#/dependentSchemas/businessRejectionReason/properties/businessAcceptance/const",keyword:"const",params:{allowedValue: "REJECTED"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err124];
}
else {
vErrors.push(err124);
}
errors++;
}
}
}
}
}
else {
const err125 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err125];
}
else {
vErrors.push(err125);
}
errors++;
}
validate44.errors = vErrors;
return errors === 0;
}
validate44.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema71 = {"type":"object","properties":{"questionId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"entityRevision":{"$ref":"#/$defs/Seq"},"correlationId":{"type":"string","format":"uuid"},"status":{"type":"string","enum":["OPEN","ANSWER_SUBMITTED","ANSWER_APPLIED","RESOLVED"]},"owner":{"type":"string","minLength":1,"maxLength":4096},"proposedOwner":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"blockingTaskIds":{"type":"array","items":{"type":"string","format":"uuid"}},"contractRevision":{"$ref":"#/$defs/Seq"},"inputDigest":{"$ref":"#/$defs/Digest"},"prompt":{"type":"string","minLength":1,"maxLength":4096},"answerSubmittedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"answerAppliedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"resolvedAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}}},"required":["questionId","workflowId","entityRevision","correlationId","status","owner","proposedOwner","blockingTaskIds","contractRevision","inputDigest","prompt","answerSubmittedAt","answerAppliedAt","resolvedAt","allowedActions"],"additionalProperties":true};

function validate48(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate48.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.questionId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "questionId"},message:"must have required property '"+"questionId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.workflowId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.entityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.correlationId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "correlationId"},message:"must have required property '"+"correlationId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.status === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.owner === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "owner"},message:"must have required property '"+"owner"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.proposedOwner === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "proposedOwner"},message:"must have required property '"+"proposedOwner"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.blockingTaskIds === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "blockingTaskIds"},message:"must have required property '"+"blockingTaskIds"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.contractRevision === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "contractRevision"},message:"must have required property '"+"contractRevision"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.inputDigest === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "inputDigest"},message:"must have required property '"+"inputDigest"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.prompt === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "prompt"},message:"must have required property '"+"prompt"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.answerSubmittedAt === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "answerSubmittedAt"},message:"must have required property '"+"answerSubmittedAt"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.answerAppliedAt === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "answerAppliedAt"},message:"must have required property '"+"answerAppliedAt"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.resolvedAt === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resolvedAt"},message:"must have required property '"+"resolvedAt"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.allowedActions === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "allowedActions"},message:"must have required property '"+"allowedActions"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.questionId !== undefined){
let data0 = data.questionId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err15 = {instancePath:instancePath+"/questionId",schemaPath:"#/properties/questionId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/questionId",schemaPath:"#/properties/questionId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.workflowId !== undefined){
let data1 = data.workflowId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err17 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.entityRevision !== undefined){
let data2 = data.entityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err19 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.correlationId !== undefined){
let data3 = data.correlationId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err21 = {instancePath:instancePath+"/correlationId",schemaPath:"#/properties/correlationId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
else {
const err22 = {instancePath:instancePath+"/correlationId",schemaPath:"#/properties/correlationId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.status !== undefined){
let data4 = data.status;
if(typeof data4 !== "string"){
const err23 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
if(!((((data4 === "OPEN") || (data4 === "ANSWER_SUBMITTED")) || (data4 === "ANSWER_APPLIED")) || (data4 === "RESOLVED"))){
const err24 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/enum",keyword:"enum",params:{allowedValues: schema71.properties.status.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
if(data.owner !== undefined){
let data5 = data.owner;
if(typeof data5 === "string"){
if(func1(data5) > 4096){
const err25 = {instancePath:instancePath+"/owner",schemaPath:"#/properties/owner/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(func1(data5) < 1){
const err26 = {instancePath:instancePath+"/owner",schemaPath:"#/properties/owner/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
else {
const err27 = {instancePath:instancePath+"/owner",schemaPath:"#/properties/owner/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
if(data.proposedOwner !== undefined){
let data6 = data.proposedOwner;
const _errs16 = errors;
let valid2 = false;
const _errs17 = errors;
if(typeof data6 === "string"){
if(func1(data6) > 4096){
const err28 = {instancePath:instancePath+"/proposedOwner",schemaPath:"#/properties/proposedOwner/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
if(func1(data6) < 1){
const err29 = {instancePath:instancePath+"/proposedOwner",schemaPath:"#/properties/proposedOwner/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
else {
const err30 = {instancePath:instancePath+"/proposedOwner",schemaPath:"#/properties/proposedOwner/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
var _valid0 = _errs17 === errors;
valid2 = valid2 || _valid0;
const _errs19 = errors;
if(data6 !== null){
const err31 = {instancePath:instancePath+"/proposedOwner",schemaPath:"#/properties/proposedOwner/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
var _valid0 = _errs19 === errors;
valid2 = valid2 || _valid0;
if(!valid2){
const err32 = {instancePath:instancePath+"/proposedOwner",schemaPath:"#/properties/proposedOwner/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
else {
errors = _errs16;
if(vErrors !== null){
if(_errs16){
vErrors.length = _errs16;
}
else {
vErrors = null;
}
}
}
}
if(data.blockingTaskIds !== undefined){
let data7 = data.blockingTaskIds;
if(Array.isArray(data7)){
const len0 = data7.length;
for(let i0=0; i0<len0; i0++){
let data8 = data7[i0];
if(typeof data8 === "string"){
if(!(formats0.test(data8))){
const err33 = {instancePath:instancePath+"/blockingTaskIds/" + i0,schemaPath:"#/properties/blockingTaskIds/items/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
else {
const err34 = {instancePath:instancePath+"/blockingTaskIds/" + i0,schemaPath:"#/properties/blockingTaskIds/items/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
}
else {
const err35 = {instancePath:instancePath+"/blockingTaskIds",schemaPath:"#/properties/blockingTaskIds/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
}
if(data.contractRevision !== undefined){
let data9 = data.contractRevision;
if(typeof data9 === "string"){
if(!pattern5.test(data9)){
const err36 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
else {
const err37 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
if(data.inputDigest !== undefined){
let data10 = data.inputDigest;
if(typeof data10 === "string"){
if(!pattern4.test(data10)){
const err38 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
else {
const err39 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
}
if(data.prompt !== undefined){
let data11 = data.prompt;
if(typeof data11 === "string"){
if(func1(data11) > 4096){
const err40 = {instancePath:instancePath+"/prompt",schemaPath:"#/properties/prompt/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
if(func1(data11) < 1){
const err41 = {instancePath:instancePath+"/prompt",schemaPath:"#/properties/prompt/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
}
else {
const err42 = {instancePath:instancePath+"/prompt",schemaPath:"#/properties/prompt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
if(data.answerSubmittedAt !== undefined){
let data12 = data.answerSubmittedAt;
const _errs34 = errors;
let valid7 = false;
const _errs35 = errors;
if(typeof data12 === "string"){
if(!(formats8.validate(data12))){
const err43 = {instancePath:instancePath+"/answerSubmittedAt",schemaPath:"#/properties/answerSubmittedAt/anyOf/0/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
}
else {
const err44 = {instancePath:instancePath+"/answerSubmittedAt",schemaPath:"#/properties/answerSubmittedAt/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
var _valid1 = _errs35 === errors;
valid7 = valid7 || _valid1;
const _errs37 = errors;
if(data12 !== null){
const err45 = {instancePath:instancePath+"/answerSubmittedAt",schemaPath:"#/properties/answerSubmittedAt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
var _valid1 = _errs37 === errors;
valid7 = valid7 || _valid1;
if(!valid7){
const err46 = {instancePath:instancePath+"/answerSubmittedAt",schemaPath:"#/properties/answerSubmittedAt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
else {
errors = _errs34;
if(vErrors !== null){
if(_errs34){
vErrors.length = _errs34;
}
else {
vErrors = null;
}
}
}
}
if(data.answerAppliedAt !== undefined){
let data13 = data.answerAppliedAt;
const _errs40 = errors;
let valid8 = false;
const _errs41 = errors;
if(typeof data13 === "string"){
if(!(formats8.validate(data13))){
const err47 = {instancePath:instancePath+"/answerAppliedAt",schemaPath:"#/properties/answerAppliedAt/anyOf/0/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
}
else {
const err48 = {instancePath:instancePath+"/answerAppliedAt",schemaPath:"#/properties/answerAppliedAt/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
var _valid2 = _errs41 === errors;
valid8 = valid8 || _valid2;
const _errs43 = errors;
if(data13 !== null){
const err49 = {instancePath:instancePath+"/answerAppliedAt",schemaPath:"#/properties/answerAppliedAt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
var _valid2 = _errs43 === errors;
valid8 = valid8 || _valid2;
if(!valid8){
const err50 = {instancePath:instancePath+"/answerAppliedAt",schemaPath:"#/properties/answerAppliedAt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
else {
errors = _errs40;
if(vErrors !== null){
if(_errs40){
vErrors.length = _errs40;
}
else {
vErrors = null;
}
}
}
}
if(data.resolvedAt !== undefined){
let data14 = data.resolvedAt;
const _errs46 = errors;
let valid9 = false;
const _errs47 = errors;
if(typeof data14 === "string"){
if(!(formats8.validate(data14))){
const err51 = {instancePath:instancePath+"/resolvedAt",schemaPath:"#/properties/resolvedAt/anyOf/0/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
else {
const err52 = {instancePath:instancePath+"/resolvedAt",schemaPath:"#/properties/resolvedAt/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
var _valid3 = _errs47 === errors;
valid9 = valid9 || _valid3;
const _errs49 = errors;
if(data14 !== null){
const err53 = {instancePath:instancePath+"/resolvedAt",schemaPath:"#/properties/resolvedAt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
var _valid3 = _errs49 === errors;
valid9 = valid9 || _valid3;
if(!valid9){
const err54 = {instancePath:instancePath+"/resolvedAt",schemaPath:"#/properties/resolvedAt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
else {
errors = _errs46;
if(vErrors !== null){
if(_errs46){
vErrors.length = _errs46;
}
else {
vErrors = null;
}
}
}
}
if(data.allowedActions !== undefined){
let data15 = data.allowedActions;
if(Array.isArray(data15)){
const len1 = data15.length;
for(let i1=0; i1<len1; i1++){
if(!(validate26(data15[i1], {instancePath:instancePath+"/allowedActions/" + i1,parentData:data15,parentDataProperty:i1,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate26.errors : vErrors.concat(validate26.errors);
errors = vErrors.length;
}
}
}
else {
const err55 = {instancePath:instancePath+"/allowedActions",schemaPath:"#/properties/allowedActions/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
}
}
else {
const err56 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
validate48.errors = vErrors;
return errors === 0;
}
validate48.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema75 = {"type":"object","properties":{"decisionId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"runId":{"type":"string","format":"uuid"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"nativeRef":{},"status":{"type":"string","enum":["OPEN","CLAIMED","ANSWERED","EXPIRED","UNKNOWN"]},"hostSessionId":{"type":"string","format":"uuid","description":"Host internal sessions.session_id UUID, not provider DriverSession.nativeSessionId; provider native string is not exposed here."}},"required":["decisionId","hostId","runId","hostSessionId","bindingGeneration","nativeRef","status"],"additionalProperties":true,"description":"nativeRef retains JSON type; use decisionId via existing native answer endpoint, never a workflow Question id or stringified nativeRef."};

function validate51(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate51.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.decisionId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "decisionId"},message:"must have required property '"+"decisionId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.hostId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostId"},message:"must have required property '"+"hostId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.runId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "runId"},message:"must have required property '"+"runId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.hostSessionId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostSessionId"},message:"must have required property '"+"hostSessionId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.bindingGeneration === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingGeneration"},message:"must have required property '"+"bindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.nativeRef === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "nativeRef"},message:"must have required property '"+"nativeRef"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.status === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.decisionId !== undefined){
let data0 = data.decisionId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err7 = {instancePath:instancePath+"/decisionId",schemaPath:"#/properties/decisionId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/decisionId",schemaPath:"#/properties/decisionId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.hostId !== undefined){
let data1 = data.hostId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err9 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.runId !== undefined){
let data2 = data.runId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err11 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
else {
const err12 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.bindingGeneration !== undefined){
let data3 = data.bindingGeneration;
if(typeof data3 === "string"){
if(!pattern5.test(data3)){
const err13 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.status !== undefined){
let data4 = data.status;
if(typeof data4 !== "string"){
const err15 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(!(((((data4 === "OPEN") || (data4 === "CLAIMED")) || (data4 === "ANSWERED")) || (data4 === "EXPIRED")) || (data4 === "UNKNOWN"))){
const err16 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/enum",keyword:"enum",params:{allowedValues: schema75.properties.status.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.hostSessionId !== undefined){
let data5 = data.hostSessionId;
if(typeof data5 === "string"){
if(!(formats0.test(data5))){
const err17 = {instancePath:instancePath+"/hostSessionId",schemaPath:"#/properties/hostSessionId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/hostSessionId",schemaPath:"#/properties/hostSessionId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
}
else {
const err19 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
validate51.errors = vErrors;
return errors === 0;
}
validate51.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema77 = {"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"executionContextId":{"type":"string","format":"uuid"},"manifestDigest":{"$ref":"#/$defs/Digest"},"sourceRevision":{"type":"string","minLength":1,"maxLength":4096},"environmentDigest":{"$ref":"#/$defs/Digest"},"complete":{"type":"boolean"}},"required":["resultId","candidateRevision","taskId","attemptId","executionContextId","manifestDigest","sourceRevision","environmentDigest","complete"],"additionalProperties":true};

function validate53(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate53.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.resultId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.candidateRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateRevision"},message:"must have required property '"+"candidateRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.taskId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "taskId"},message:"must have required property '"+"taskId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.attemptId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "attemptId"},message:"must have required property '"+"attemptId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.executionContextId === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "executionContextId"},message:"must have required property '"+"executionContextId"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.manifestDigest === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "manifestDigest"},message:"must have required property '"+"manifestDigest"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.sourceRevision === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "sourceRevision"},message:"must have required property '"+"sourceRevision"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.environmentDigest === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "environmentDigest"},message:"must have required property '"+"environmentDigest"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.complete === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "complete"},message:"must have required property '"+"complete"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.resultId !== undefined){
let data0 = data.resultId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err9 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.candidateRevision !== undefined){
let data1 = data.candidateRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err11 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
else {
const err12 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.taskId !== undefined){
let data2 = data.taskId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err13 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.attemptId !== undefined){
let data3 = data.attemptId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err15 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.executionContextId !== undefined){
let data4 = data.executionContextId;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err17 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.manifestDigest !== undefined){
let data5 = data.manifestDigest;
if(typeof data5 === "string"){
if(!pattern4.test(data5)){
const err19 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.sourceRevision !== undefined){
let data6 = data.sourceRevision;
if(typeof data6 === "string"){
if(func1(data6) > 4096){
const err21 = {instancePath:instancePath+"/sourceRevision",schemaPath:"#/properties/sourceRevision/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(func1(data6) < 1){
const err22 = {instancePath:instancePath+"/sourceRevision",schemaPath:"#/properties/sourceRevision/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
else {
const err23 = {instancePath:instancePath+"/sourceRevision",schemaPath:"#/properties/sourceRevision/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
if(data.environmentDigest !== undefined){
let data7 = data.environmentDigest;
if(typeof data7 === "string"){
if(!pattern4.test(data7)){
const err24 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
else {
const err25 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
if(data.complete !== undefined){
if(typeof data.complete !== "boolean"){
const err26 = {instancePath:instancePath+"/complete",schemaPath:"#/properties/complete/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
}
else {
const err27 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
validate53.errors = vErrors;
return errors === 0;
}
validate53.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema81 = {"type":"object","properties":{"reviewTaskId":{"type":"string","format":"uuid"},"reviewAttemptId":{"type":"string","format":"uuid"},"reviewTargetTaskId":{"type":"string","format":"uuid"},"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"acceptanceDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"reviewerBindingId":{"type":"string","format":"uuid"},"checks":{"type":"array","items":{"$ref":"#/$defs/Check"}},"status":{"type":"string","enum":["PENDING","ACCEPTED","REJECTED","STALE"]},"acceptanceDisposition":{"anyOf":[{"type":"string","enum":["PASSED","WITH_EXCEPTIONS"]},{"type":"null"}]},"executionCloseout":{"type":"string","enum":["CONFIRMED","UNCONFIRMED"]},"candidateIntegrity":{"type":"string","enum":["VERIFIED","INVALID","UNKNOWN"]},"reviewerIdentity":{"type":"string","enum":["VERIFIED","INVALID","UNKNOWN"]}},"required":["reviewTaskId","reviewAttemptId","reviewTargetTaskId","resultId","candidateRevision","acceptanceDigest","environmentDigest","reviewerBindingId","checks","status","acceptanceDisposition","executionCloseout","candidateIntegrity","reviewerIdentity"],"additionalProperties":true,"allOf":[{"if":{"properties":{"status":{"const":"ACCEPTED"}},"required":["status"]},"then":{"properties":{"acceptanceDisposition":{"type":"string","enum":["PASSED","WITH_EXCEPTIONS"]},"executionCloseout":{"const":"CONFIRMED"},"candidateIntegrity":{"const":"VERIFIED"},"reviewerIdentity":{"const":"VERIFIED"},"checks":{"type":"array","minItems":1,"contains":{"type":"object","properties":{"required":{"const":true}},"required":["required"]}}}},"else":{"properties":{"acceptanceDisposition":{"type":"null"}}}},{"if":{"properties":{"acceptanceDisposition":{"const":"PASSED"}},"required":["acceptanceDisposition"]},"then":{"properties":{"checks":{"type":"array","items":{"not":{"type":"object","properties":{"required":{"const":true},"status":{"enum":["FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]}},"required":["required","status"]}}}}}},{"if":{"properties":{"acceptanceDisposition":{"const":"WITH_EXCEPTIONS"}},"required":["acceptanceDisposition"]},"then":{"properties":{"checks":{"type":"array","contains":{"type":"object","properties":{"required":{"const":true},"status":{"enum":["FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]}},"required":["required","status"]},"items":{"type":"object","if":{"type":"object","properties":{"required":{"const":true},"status":{"enum":["FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]}},"required":["required","status"]},"then":{"type":"object","properties":{"waiver":{"$ref":"#/$defs/Waiver"}}}}}}}}]};
const schema82 = {"type":"object","properties":{"waiverId":{"type":"string","format":"uuid"},"originalCheckId":{"type":"string","format":"uuid"},"reason":{"type":"string","minLength":1,"maxLength":4096},"scope":{"type":"string","minLength":1,"maxLength":4096},"approvedBy":{"type":"string","minLength":1,"maxLength":4096},"approvedAt":{"type":"string","format":"date-time"}},"required":["waiverId","originalCheckId","reason","scope","approvedBy","approvedAt"],"additionalProperties":true};
const schema86 = {"type":"object","properties":{"checkId":{"type":"string","format":"uuid"},"name":{"type":"string","minLength":1,"maxLength":4096},"required":{"type":"boolean"},"status":{"type":"string","enum":["PASS","FAIL","SKIPPED","UNKNOWN","NOT_APPLICABLE"]},"evidenceRef":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"waiver":{"anyOf":[{"$ref":"#/$defs/Waiver"},{"type":"null"}]}},"required":["checkId","name","required","status","evidenceRef","waiver"],"additionalProperties":true};

function validate56(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate56.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.checkId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "checkId"},message:"must have required property '"+"checkId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.name === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.required === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "required"},message:"must have required property '"+"required"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.status === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.evidenceRef === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "evidenceRef"},message:"must have required property '"+"evidenceRef"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.waiver === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "waiver"},message:"must have required property '"+"waiver"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.checkId !== undefined){
let data0 = data.checkId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err6 = {instancePath:instancePath+"/checkId",schemaPath:"#/properties/checkId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
else {
const err7 = {instancePath:instancePath+"/checkId",schemaPath:"#/properties/checkId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.name !== undefined){
let data1 = data.name;
if(typeof data1 === "string"){
if(func1(data1) > 4096){
const err8 = {instancePath:instancePath+"/name",schemaPath:"#/properties/name/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(func1(data1) < 1){
const err9 = {instancePath:instancePath+"/name",schemaPath:"#/properties/name/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/name",schemaPath:"#/properties/name/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.required !== undefined){
if(typeof data.required !== "boolean"){
const err11 = {instancePath:instancePath+"/required",schemaPath:"#/properties/required/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.status !== undefined){
let data3 = data.status;
if(typeof data3 !== "string"){
const err12 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(!(((((data3 === "PASS") || (data3 === "FAIL")) || (data3 === "SKIPPED")) || (data3 === "UNKNOWN")) || (data3 === "NOT_APPLICABLE"))){
const err13 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/enum",keyword:"enum",params:{allowedValues: schema86.properties.status.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.evidenceRef !== undefined){
let data4 = data.evidenceRef;
const _errs11 = errors;
let valid1 = false;
const _errs12 = errors;
if(typeof data4 === "string"){
if(func1(data4) > 4096){
const err14 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(func1(data4) < 1){
const err15 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
var _valid0 = _errs12 === errors;
valid1 = valid1 || _valid0;
const _errs14 = errors;
if(data4 !== null){
const err17 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
var _valid0 = _errs14 === errors;
valid1 = valid1 || _valid0;
if(!valid1){
const err18 = {instancePath:instancePath+"/evidenceRef",schemaPath:"#/properties/evidenceRef/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
else {
errors = _errs11;
if(vErrors !== null){
if(_errs11){
vErrors.length = _errs11;
}
else {
vErrors = null;
}
}
}
}
if(data.waiver !== undefined){
let data5 = data.waiver;
const _errs17 = errors;
let valid2 = false;
const _errs18 = errors;
if(data5 && typeof data5 == "object" && !Array.isArray(data5)){
if(data5.waiverId === undefined){
const err19 = {instancePath:instancePath+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "waiverId"},message:"must have required property '"+"waiverId"+"'"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
if(data5.originalCheckId === undefined){
const err20 = {instancePath:instancePath+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "originalCheckId"},message:"must have required property '"+"originalCheckId"+"'"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(data5.reason === undefined){
const err21 = {instancePath:instancePath+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "reason"},message:"must have required property '"+"reason"+"'"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(data5.scope === undefined){
const err22 = {instancePath:instancePath+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "scope"},message:"must have required property '"+"scope"+"'"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
if(data5.approvedBy === undefined){
const err23 = {instancePath:instancePath+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "approvedBy"},message:"must have required property '"+"approvedBy"+"'"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
if(data5.approvedAt === undefined){
const err24 = {instancePath:instancePath+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "approvedAt"},message:"must have required property '"+"approvedAt"+"'"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(data5.waiverId !== undefined){
let data6 = data5.waiverId;
if(typeof data6 === "string"){
if(!(formats0.test(data6))){
const err25 = {instancePath:instancePath+"/waiver/waiverId",schemaPath:"#/$defs/Waiver/properties/waiverId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
else {
const err26 = {instancePath:instancePath+"/waiver/waiverId",schemaPath:"#/$defs/Waiver/properties/waiverId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data5.originalCheckId !== undefined){
let data7 = data5.originalCheckId;
if(typeof data7 === "string"){
if(!(formats0.test(data7))){
const err27 = {instancePath:instancePath+"/waiver/originalCheckId",schemaPath:"#/$defs/Waiver/properties/originalCheckId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
else {
const err28 = {instancePath:instancePath+"/waiver/originalCheckId",schemaPath:"#/$defs/Waiver/properties/originalCheckId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
if(data5.reason !== undefined){
let data8 = data5.reason;
if(typeof data8 === "string"){
if(func1(data8) > 4096){
const err29 = {instancePath:instancePath+"/waiver/reason",schemaPath:"#/$defs/Waiver/properties/reason/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
if(func1(data8) < 1){
const err30 = {instancePath:instancePath+"/waiver/reason",schemaPath:"#/$defs/Waiver/properties/reason/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
else {
const err31 = {instancePath:instancePath+"/waiver/reason",schemaPath:"#/$defs/Waiver/properties/reason/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
if(data5.scope !== undefined){
let data9 = data5.scope;
if(typeof data9 === "string"){
if(func1(data9) > 4096){
const err32 = {instancePath:instancePath+"/waiver/scope",schemaPath:"#/$defs/Waiver/properties/scope/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
if(func1(data9) < 1){
const err33 = {instancePath:instancePath+"/waiver/scope",schemaPath:"#/$defs/Waiver/properties/scope/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
else {
const err34 = {instancePath:instancePath+"/waiver/scope",schemaPath:"#/$defs/Waiver/properties/scope/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
if(data5.approvedBy !== undefined){
let data10 = data5.approvedBy;
if(typeof data10 === "string"){
if(func1(data10) > 4096){
const err35 = {instancePath:instancePath+"/waiver/approvedBy",schemaPath:"#/$defs/Waiver/properties/approvedBy/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
if(func1(data10) < 1){
const err36 = {instancePath:instancePath+"/waiver/approvedBy",schemaPath:"#/$defs/Waiver/properties/approvedBy/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
else {
const err37 = {instancePath:instancePath+"/waiver/approvedBy",schemaPath:"#/$defs/Waiver/properties/approvedBy/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
if(data5.approvedAt !== undefined){
let data11 = data5.approvedAt;
if(typeof data11 === "string"){
if(!(formats8.validate(data11))){
const err38 = {instancePath:instancePath+"/waiver/approvedAt",schemaPath:"#/$defs/Waiver/properties/approvedAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
else {
const err39 = {instancePath:instancePath+"/waiver/approvedAt",schemaPath:"#/$defs/Waiver/properties/approvedAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
}
}
else {
const err40 = {instancePath:instancePath+"/waiver",schemaPath:"#/$defs/Waiver/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
var _valid1 = _errs18 === errors;
valid2 = valid2 || _valid1;
const _errs34 = errors;
if(data5 !== null){
const err41 = {instancePath:instancePath+"/waiver",schemaPath:"#/properties/waiver/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
var _valid1 = _errs34 === errors;
valid2 = valid2 || _valid1;
if(!valid2){
const err42 = {instancePath:instancePath+"/waiver",schemaPath:"#/properties/waiver/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
else {
errors = _errs17;
if(vErrors !== null){
if(_errs17){
vErrors.length = _errs17;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err43 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
validate56.errors = vErrors;
return errors === 0;
}
validate56.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate55(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate55.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.status === undefined) && (missing0 = "status")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.status !== undefined){
if("ACCEPTED" !== data.status){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.acceptanceDisposition !== undefined){
let data1 = data.acceptanceDisposition;
if(typeof data1 !== "string"){
const err2 = {instancePath:instancePath+"/acceptanceDisposition",schemaPath:"#/allOf/0/then/properties/acceptanceDisposition/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(!((data1 === "PASSED") || (data1 === "WITH_EXCEPTIONS"))){
const err3 = {instancePath:instancePath+"/acceptanceDisposition",schemaPath:"#/allOf/0/then/properties/acceptanceDisposition/enum",keyword:"enum",params:{allowedValues: schema81.allOf[0].then.properties.acceptanceDisposition.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
if(data.executionCloseout !== undefined){
if("CONFIRMED" !== data.executionCloseout){
const err4 = {instancePath:instancePath+"/executionCloseout",schemaPath:"#/allOf/0/then/properties/executionCloseout/const",keyword:"const",params:{allowedValue: "CONFIRMED"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
if(data.candidateIntegrity !== undefined){
if("VERIFIED" !== data.candidateIntegrity){
const err5 = {instancePath:instancePath+"/candidateIntegrity",schemaPath:"#/allOf/0/then/properties/candidateIntegrity/const",keyword:"const",params:{allowedValue: "VERIFIED"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.reviewerIdentity !== undefined){
if("VERIFIED" !== data.reviewerIdentity){
const err6 = {instancePath:instancePath+"/reviewerIdentity",schemaPath:"#/allOf/0/then/properties/reviewerIdentity/const",keyword:"const",params:{allowedValue: "VERIFIED"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.checks !== undefined){
let data5 = data.checks;
if(Array.isArray(data5)){
if(data5.length < 1){
const err7 = {instancePath:instancePath+"/checks",schemaPath:"#/allOf/0/then/properties/checks/minItems",keyword:"minItems",params:{limit: 1},message:"must NOT have fewer than 1 items"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
const _errs13 = errors;
const len0 = data5.length;
for(let i0=0; i0<len0; i0++){
let data6 = data5[i0];
const _errs14 = errors;
if(data6 && typeof data6 == "object" && !Array.isArray(data6)){
if(data6.required === undefined){
const err8 = {instancePath:instancePath+"/checks/" + i0,schemaPath:"#/allOf/0/then/properties/checks/contains/required",keyword:"required",params:{missingProperty: "required"},message:"must have required property '"+"required"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data6.required !== undefined){
if(true !== data6.required){
const err9 = {instancePath:instancePath+"/checks/" + i0+"/required",schemaPath:"#/allOf/0/then/properties/checks/contains/properties/required/const",keyword:"const",params:{allowedValue: true},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
}
else {
const err10 = {instancePath:instancePath+"/checks/" + i0,schemaPath:"#/allOf/0/then/properties/checks/contains/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
var valid4 = _errs14 === errors;
if(valid4){
break;
}
}
if(!valid4){
const err11 = {instancePath:instancePath+"/checks",schemaPath:"#/allOf/0/then/properties/checks/contains",keyword:"contains",params:{minContains: 1},message:"must contain at least 1 valid item(s)"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
else {
errors = _errs13;
if(vErrors !== null){
if(_errs13){
vErrors.length = _errs13;
}
else {
vErrors = null;
}
}
}
}
else {
const err12 = {instancePath:instancePath+"/checks",schemaPath:"#/allOf/0/then/properties/checks/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.acceptanceDisposition = true;
props0.executionCloseout = true;
props0.candidateIntegrity = true;
props0.reviewerIdentity = true;
props0.checks = true;
props0.status = true;
}
ifClause0 = "then";
}
else {
const _errs17 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.acceptanceDisposition !== undefined){
if(data.acceptanceDisposition !== null){
const err13 = {instancePath:instancePath+"/acceptanceDisposition",schemaPath:"#/allOf/0/else/properties/acceptanceDisposition/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
}
var _valid0 = _errs17 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.acceptanceDisposition = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err14 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
const _errs21 = errors;
let valid7 = true;
const _errs22 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing1;
if((data.acceptanceDisposition === undefined) && (missing1 = "acceptanceDisposition")){
const err15 = {};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
else {
if(data.acceptanceDisposition !== undefined){
if("PASSED" !== data.acceptanceDisposition){
const err16 = {};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
}
}
var _valid1 = _errs22 === errors;
errors = _errs21;
if(vErrors !== null){
if(_errs21){
vErrors.length = _errs21;
}
else {
vErrors = null;
}
}
if(_valid1){
const _errs24 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.checks !== undefined){
let data10 = data.checks;
if(Array.isArray(data10)){
const len1 = data10.length;
for(let i1=0; i1<len1; i1++){
let data11 = data10[i1];
const _errs28 = errors;
const _errs29 = errors;
if(errors === _errs29){
if(data11 && typeof data11 == "object" && !Array.isArray(data11)){
let missing2;
if(((data11.required === undefined) && (missing2 = "required")) || ((data11.status === undefined) && (missing2 = "status"))){
const err17 = {};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
else {
if(data11.required !== undefined){
const _errs31 = errors;
if(true !== data11.required){
const err18 = {};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
var valid13 = _errs31 === errors;
}
else {
var valid13 = true;
}
if(valid13){
if(data11.status !== undefined){
let data13 = data11.status;
const _errs32 = errors;
if(!((((data13 === "FAIL") || (data13 === "SKIPPED")) || (data13 === "UNKNOWN")) || (data13 === "NOT_APPLICABLE"))){
const err19 = {};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
var valid13 = _errs32 === errors;
}
else {
var valid13 = true;
}
}
}
}
else {
const err20 = {};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
var valid12 = _errs29 === errors;
if(valid12){
const err21 = {instancePath:instancePath+"/checks/" + i1,schemaPath:"#/allOf/1/then/properties/checks/items/not",keyword:"not",params:{},message:"must NOT be valid"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
else {
errors = _errs28;
if(vErrors !== null){
if(_errs28){
vErrors.length = _errs28;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err22 = {instancePath:instancePath+"/checks",schemaPath:"#/allOf/1/then/properties/checks/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
}
var _valid1 = _errs24 === errors;
valid7 = _valid1;
if(valid7){
var props1 = {};
props1.checks = true;
props1.acceptanceDisposition = true;
}
}
if(!valid7){
const err23 = {instancePath,schemaPath:"#/allOf/1/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
if(props0 !== true && props1 !== undefined){
if(props1 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props1);
}
}
const _errs34 = errors;
let valid14 = true;
const _errs35 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing3;
if((data.acceptanceDisposition === undefined) && (missing3 = "acceptanceDisposition")){
const err24 = {};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
else {
if(data.acceptanceDisposition !== undefined){
if("WITH_EXCEPTIONS" !== data.acceptanceDisposition){
const err25 = {};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
}
}
var _valid2 = _errs35 === errors;
errors = _errs34;
if(vErrors !== null){
if(_errs34){
vErrors.length = _errs34;
}
else {
vErrors = null;
}
}
if(_valid2){
const _errs37 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.checks !== undefined){
let data15 = data.checks;
if(Array.isArray(data15)){
const len2 = data15.length;
for(let i2=0; i2<len2; i2++){
let data16 = data15[i2];
if(!(data16 && typeof data16 == "object" && !Array.isArray(data16))){
const err26 = {instancePath:instancePath+"/checks/" + i2,schemaPath:"#/allOf/2/then/properties/checks/items/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
const _errs42 = errors;
let valid19 = true;
const _errs43 = errors;
if(errors === _errs43){
if(data16 && typeof data16 == "object" && !Array.isArray(data16)){
let missing4;
if(((data16.required === undefined) && (missing4 = "required")) || ((data16.status === undefined) && (missing4 = "status"))){
const err27 = {};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
else {
if(data16.required !== undefined){
const _errs45 = errors;
if(true !== data16.required){
const err28 = {};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
var valid20 = _errs45 === errors;
}
else {
var valid20 = true;
}
if(valid20){
if(data16.status !== undefined){
let data18 = data16.status;
const _errs46 = errors;
if(!((((data18 === "FAIL") || (data18 === "SKIPPED")) || (data18 === "UNKNOWN")) || (data18 === "NOT_APPLICABLE"))){
const err29 = {};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
var valid20 = _errs46 === errors;
}
else {
var valid20 = true;
}
}
}
}
else {
const err30 = {};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
var _valid3 = _errs43 === errors;
errors = _errs42;
if(vErrors !== null){
if(_errs42){
vErrors.length = _errs42;
}
else {
vErrors = null;
}
}
if(_valid3){
const _errs47 = errors;
if(data16 && typeof data16 == "object" && !Array.isArray(data16)){
if(data16.waiver !== undefined){
let data19 = data16.waiver;
if(data19 && typeof data19 == "object" && !Array.isArray(data19)){
if(data19.waiverId === undefined){
const err31 = {instancePath:instancePath+"/checks/" + i2+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "waiverId"},message:"must have required property '"+"waiverId"+"'"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
if(data19.originalCheckId === undefined){
const err32 = {instancePath:instancePath+"/checks/" + i2+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "originalCheckId"},message:"must have required property '"+"originalCheckId"+"'"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
if(data19.reason === undefined){
const err33 = {instancePath:instancePath+"/checks/" + i2+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "reason"},message:"must have required property '"+"reason"+"'"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
if(data19.scope === undefined){
const err34 = {instancePath:instancePath+"/checks/" + i2+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "scope"},message:"must have required property '"+"scope"+"'"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
if(data19.approvedBy === undefined){
const err35 = {instancePath:instancePath+"/checks/" + i2+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "approvedBy"},message:"must have required property '"+"approvedBy"+"'"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
if(data19.approvedAt === undefined){
const err36 = {instancePath:instancePath+"/checks/" + i2+"/waiver",schemaPath:"#/$defs/Waiver/required",keyword:"required",params:{missingProperty: "approvedAt"},message:"must have required property '"+"approvedAt"+"'"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
if(data19.waiverId !== undefined){
let data20 = data19.waiverId;
if(typeof data20 === "string"){
if(!(formats0.test(data20))){
const err37 = {instancePath:instancePath+"/checks/" + i2+"/waiver/waiverId",schemaPath:"#/$defs/Waiver/properties/waiverId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
else {
const err38 = {instancePath:instancePath+"/checks/" + i2+"/waiver/waiverId",schemaPath:"#/$defs/Waiver/properties/waiverId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
if(data19.originalCheckId !== undefined){
let data21 = data19.originalCheckId;
if(typeof data21 === "string"){
if(!(formats0.test(data21))){
const err39 = {instancePath:instancePath+"/checks/" + i2+"/waiver/originalCheckId",schemaPath:"#/$defs/Waiver/properties/originalCheckId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
}
else {
const err40 = {instancePath:instancePath+"/checks/" + i2+"/waiver/originalCheckId",schemaPath:"#/$defs/Waiver/properties/originalCheckId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
}
if(data19.reason !== undefined){
let data22 = data19.reason;
if(typeof data22 === "string"){
if(func1(data22) > 4096){
const err41 = {instancePath:instancePath+"/checks/" + i2+"/waiver/reason",schemaPath:"#/$defs/Waiver/properties/reason/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
if(func1(data22) < 1){
const err42 = {instancePath:instancePath+"/checks/" + i2+"/waiver/reason",schemaPath:"#/$defs/Waiver/properties/reason/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
else {
const err43 = {instancePath:instancePath+"/checks/" + i2+"/waiver/reason",schemaPath:"#/$defs/Waiver/properties/reason/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
}
if(data19.scope !== undefined){
let data23 = data19.scope;
if(typeof data23 === "string"){
if(func1(data23) > 4096){
const err44 = {instancePath:instancePath+"/checks/" + i2+"/waiver/scope",schemaPath:"#/$defs/Waiver/properties/scope/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
if(func1(data23) < 1){
const err45 = {instancePath:instancePath+"/checks/" + i2+"/waiver/scope",schemaPath:"#/$defs/Waiver/properties/scope/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
}
else {
const err46 = {instancePath:instancePath+"/checks/" + i2+"/waiver/scope",schemaPath:"#/$defs/Waiver/properties/scope/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
}
if(data19.approvedBy !== undefined){
let data24 = data19.approvedBy;
if(typeof data24 === "string"){
if(func1(data24) > 4096){
const err47 = {instancePath:instancePath+"/checks/" + i2+"/waiver/approvedBy",schemaPath:"#/$defs/Waiver/properties/approvedBy/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
if(func1(data24) < 1){
const err48 = {instancePath:instancePath+"/checks/" + i2+"/waiver/approvedBy",schemaPath:"#/$defs/Waiver/properties/approvedBy/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
}
else {
const err49 = {instancePath:instancePath+"/checks/" + i2+"/waiver/approvedBy",schemaPath:"#/$defs/Waiver/properties/approvedBy/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
}
if(data19.approvedAt !== undefined){
let data25 = data19.approvedAt;
if(typeof data25 === "string"){
if(!(formats8.validate(data25))){
const err50 = {instancePath:instancePath+"/checks/" + i2+"/waiver/approvedAt",schemaPath:"#/$defs/Waiver/properties/approvedAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
}
else {
const err51 = {instancePath:instancePath+"/checks/" + i2+"/waiver/approvedAt",schemaPath:"#/$defs/Waiver/properties/approvedAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
}
else {
const err52 = {instancePath:instancePath+"/checks/" + i2+"/waiver",schemaPath:"#/$defs/Waiver/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
}
}
else {
const err53 = {instancePath:instancePath+"/checks/" + i2,schemaPath:"#/allOf/2/then/properties/checks/items/then/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
var _valid3 = _errs47 === errors;
valid19 = _valid3;
if(valid19){
var props2 = {};
props2.waiver = true;
props2.required = true;
props2.status = true;
}
}
if(!valid19){
const err54 = {instancePath:instancePath+"/checks/" + i2,schemaPath:"#/allOf/2/then/properties/checks/items/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
}
const _errs65 = errors;
const len3 = data15.length;
for(let i3=0; i3<len3; i3++){
let data26 = data15[i3];
const _errs66 = errors;
if(data26 && typeof data26 == "object" && !Array.isArray(data26)){
if(data26.required === undefined){
const err55 = {instancePath:instancePath+"/checks/" + i3,schemaPath:"#/allOf/2/then/properties/checks/contains/required",keyword:"required",params:{missingProperty: "required"},message:"must have required property '"+"required"+"'"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
if(data26.status === undefined){
const err56 = {instancePath:instancePath+"/checks/" + i3,schemaPath:"#/allOf/2/then/properties/checks/contains/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
if(data26.required !== undefined){
if(true !== data26.required){
const err57 = {instancePath:instancePath+"/checks/" + i3+"/required",schemaPath:"#/allOf/2/then/properties/checks/contains/properties/required/const",keyword:"const",params:{allowedValue: true},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err57];
}
else {
vErrors.push(err57);
}
errors++;
}
}
if(data26.status !== undefined){
let data28 = data26.status;
if(!((((data28 === "FAIL") || (data28 === "SKIPPED")) || (data28 === "UNKNOWN")) || (data28 === "NOT_APPLICABLE"))){
const err58 = {instancePath:instancePath+"/checks/" + i3+"/status",schemaPath:"#/allOf/2/then/properties/checks/contains/properties/status/enum",keyword:"enum",params:{allowedValues: schema81.allOf[2].then.properties.checks.contains.properties.status.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err58];
}
else {
vErrors.push(err58);
}
errors++;
}
}
}
else {
const err59 = {instancePath:instancePath+"/checks/" + i3,schemaPath:"#/allOf/2/then/properties/checks/contains/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err59];
}
else {
vErrors.push(err59);
}
errors++;
}
var valid24 = _errs66 === errors;
if(valid24){
break;
}
}
if(!valid24){
const err60 = {instancePath:instancePath+"/checks",schemaPath:"#/allOf/2/then/properties/checks/contains",keyword:"contains",params:{minContains: 1},message:"must contain at least 1 valid item(s)"};
if(vErrors === null){
vErrors = [err60];
}
else {
vErrors.push(err60);
}
errors++;
}
else {
errors = _errs65;
if(vErrors !== null){
if(_errs65){
vErrors.length = _errs65;
}
else {
vErrors = null;
}
}
}
}
else {
const err61 = {instancePath:instancePath+"/checks",schemaPath:"#/allOf/2/then/properties/checks/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err61];
}
else {
vErrors.push(err61);
}
errors++;
}
}
}
var _valid2 = _errs37 === errors;
valid14 = _valid2;
if(valid14){
var props3 = {};
props3.checks = true;
props3.acceptanceDisposition = true;
}
}
if(!valid14){
const err62 = {instancePath,schemaPath:"#/allOf/2/if",keyword:"if",params:{failingKeyword: "then"},message:"must match \"then\" schema"};
if(vErrors === null){
vErrors = [err62];
}
else {
vErrors.push(err62);
}
errors++;
}
if(props0 !== true && props3 !== undefined){
if(props3 === true){
props0 = true;
}
else {
props0 = props0 || {};
Object.assign(props0, props3);
}
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.reviewTaskId === undefined){
const err63 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewTaskId"},message:"must have required property '"+"reviewTaskId"+"'"};
if(vErrors === null){
vErrors = [err63];
}
else {
vErrors.push(err63);
}
errors++;
}
if(data.reviewAttemptId === undefined){
const err64 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewAttemptId"},message:"must have required property '"+"reviewAttemptId"+"'"};
if(vErrors === null){
vErrors = [err64];
}
else {
vErrors.push(err64);
}
errors++;
}
if(data.reviewTargetTaskId === undefined){
const err65 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewTargetTaskId"},message:"must have required property '"+"reviewTargetTaskId"+"'"};
if(vErrors === null){
vErrors = [err65];
}
else {
vErrors.push(err65);
}
errors++;
}
if(data.resultId === undefined){
const err66 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err66];
}
else {
vErrors.push(err66);
}
errors++;
}
if(data.candidateRevision === undefined){
const err67 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateRevision"},message:"must have required property '"+"candidateRevision"+"'"};
if(vErrors === null){
vErrors = [err67];
}
else {
vErrors.push(err67);
}
errors++;
}
if(data.acceptanceDigest === undefined){
const err68 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceDigest"},message:"must have required property '"+"acceptanceDigest"+"'"};
if(vErrors === null){
vErrors = [err68];
}
else {
vErrors.push(err68);
}
errors++;
}
if(data.environmentDigest === undefined){
const err69 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "environmentDigest"},message:"must have required property '"+"environmentDigest"+"'"};
if(vErrors === null){
vErrors = [err69];
}
else {
vErrors.push(err69);
}
errors++;
}
if(data.reviewerBindingId === undefined){
const err70 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewerBindingId"},message:"must have required property '"+"reviewerBindingId"+"'"};
if(vErrors === null){
vErrors = [err70];
}
else {
vErrors.push(err70);
}
errors++;
}
if(data.checks === undefined){
const err71 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "checks"},message:"must have required property '"+"checks"+"'"};
if(vErrors === null){
vErrors = [err71];
}
else {
vErrors.push(err71);
}
errors++;
}
if(data.status === undefined){
const err72 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err72];
}
else {
vErrors.push(err72);
}
errors++;
}
if(data.acceptanceDisposition === undefined){
const err73 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceDisposition"},message:"must have required property '"+"acceptanceDisposition"+"'"};
if(vErrors === null){
vErrors = [err73];
}
else {
vErrors.push(err73);
}
errors++;
}
if(data.executionCloseout === undefined){
const err74 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "executionCloseout"},message:"must have required property '"+"executionCloseout"+"'"};
if(vErrors === null){
vErrors = [err74];
}
else {
vErrors.push(err74);
}
errors++;
}
if(data.candidateIntegrity === undefined){
const err75 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateIntegrity"},message:"must have required property '"+"candidateIntegrity"+"'"};
if(vErrors === null){
vErrors = [err75];
}
else {
vErrors.push(err75);
}
errors++;
}
if(data.reviewerIdentity === undefined){
const err76 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewerIdentity"},message:"must have required property '"+"reviewerIdentity"+"'"};
if(vErrors === null){
vErrors = [err76];
}
else {
vErrors.push(err76);
}
errors++;
}
if(data.reviewTaskId !== undefined){
let data29 = data.reviewTaskId;
if(typeof data29 === "string"){
if(!(formats0.test(data29))){
const err77 = {instancePath:instancePath+"/reviewTaskId",schemaPath:"#/properties/reviewTaskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err77];
}
else {
vErrors.push(err77);
}
errors++;
}
}
else {
const err78 = {instancePath:instancePath+"/reviewTaskId",schemaPath:"#/properties/reviewTaskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err78];
}
else {
vErrors.push(err78);
}
errors++;
}
}
if(data.reviewAttemptId !== undefined){
let data30 = data.reviewAttemptId;
if(typeof data30 === "string"){
if(!(formats0.test(data30))){
const err79 = {instancePath:instancePath+"/reviewAttemptId",schemaPath:"#/properties/reviewAttemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err79];
}
else {
vErrors.push(err79);
}
errors++;
}
}
else {
const err80 = {instancePath:instancePath+"/reviewAttemptId",schemaPath:"#/properties/reviewAttemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err80];
}
else {
vErrors.push(err80);
}
errors++;
}
}
if(data.reviewTargetTaskId !== undefined){
let data31 = data.reviewTargetTaskId;
if(typeof data31 === "string"){
if(!(formats0.test(data31))){
const err81 = {instancePath:instancePath+"/reviewTargetTaskId",schemaPath:"#/properties/reviewTargetTaskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err81];
}
else {
vErrors.push(err81);
}
errors++;
}
}
else {
const err82 = {instancePath:instancePath+"/reviewTargetTaskId",schemaPath:"#/properties/reviewTargetTaskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err82];
}
else {
vErrors.push(err82);
}
errors++;
}
}
if(data.resultId !== undefined){
let data32 = data.resultId;
if(typeof data32 === "string"){
if(!(formats0.test(data32))){
const err83 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err83];
}
else {
vErrors.push(err83);
}
errors++;
}
}
else {
const err84 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err84];
}
else {
vErrors.push(err84);
}
errors++;
}
}
if(data.candidateRevision !== undefined){
let data33 = data.candidateRevision;
if(typeof data33 === "string"){
if(!pattern5.test(data33)){
const err85 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err85];
}
else {
vErrors.push(err85);
}
errors++;
}
}
else {
const err86 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err86];
}
else {
vErrors.push(err86);
}
errors++;
}
}
if(data.acceptanceDigest !== undefined){
let data34 = data.acceptanceDigest;
if(typeof data34 === "string"){
if(!pattern4.test(data34)){
const err87 = {instancePath:instancePath+"/acceptanceDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err87];
}
else {
vErrors.push(err87);
}
errors++;
}
}
else {
const err88 = {instancePath:instancePath+"/acceptanceDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err88];
}
else {
vErrors.push(err88);
}
errors++;
}
}
if(data.environmentDigest !== undefined){
let data35 = data.environmentDigest;
if(typeof data35 === "string"){
if(!pattern4.test(data35)){
const err89 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err89];
}
else {
vErrors.push(err89);
}
errors++;
}
}
else {
const err90 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err90];
}
else {
vErrors.push(err90);
}
errors++;
}
}
if(data.reviewerBindingId !== undefined){
let data36 = data.reviewerBindingId;
if(typeof data36 === "string"){
if(!(formats0.test(data36))){
const err91 = {instancePath:instancePath+"/reviewerBindingId",schemaPath:"#/properties/reviewerBindingId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err91];
}
else {
vErrors.push(err91);
}
errors++;
}
}
else {
const err92 = {instancePath:instancePath+"/reviewerBindingId",schemaPath:"#/properties/reviewerBindingId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err92];
}
else {
vErrors.push(err92);
}
errors++;
}
}
if(data.checks !== undefined){
let data37 = data.checks;
if(Array.isArray(data37)){
const len4 = data37.length;
for(let i4=0; i4<len4; i4++){
if(!(validate56(data37[i4], {instancePath:instancePath+"/checks/" + i4,parentData:data37,parentDataProperty:i4,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate56.errors : vErrors.concat(validate56.errors);
errors = vErrors.length;
}
}
}
else {
const err93 = {instancePath:instancePath+"/checks",schemaPath:"#/properties/checks/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err93];
}
else {
vErrors.push(err93);
}
errors++;
}
}
if(data.status !== undefined){
let data39 = data.status;
if(typeof data39 !== "string"){
const err94 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err94];
}
else {
vErrors.push(err94);
}
errors++;
}
if(!((((data39 === "PENDING") || (data39 === "ACCEPTED")) || (data39 === "REJECTED")) || (data39 === "STALE"))){
const err95 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/enum",keyword:"enum",params:{allowedValues: schema81.properties.status.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err95];
}
else {
vErrors.push(err95);
}
errors++;
}
}
if(data.acceptanceDisposition !== undefined){
let data40 = data.acceptanceDisposition;
const _errs96 = errors;
let valid32 = false;
const _errs97 = errors;
if(typeof data40 !== "string"){
const err96 = {instancePath:instancePath+"/acceptanceDisposition",schemaPath:"#/properties/acceptanceDisposition/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err96];
}
else {
vErrors.push(err96);
}
errors++;
}
if(!((data40 === "PASSED") || (data40 === "WITH_EXCEPTIONS"))){
const err97 = {instancePath:instancePath+"/acceptanceDisposition",schemaPath:"#/properties/acceptanceDisposition/anyOf/0/enum",keyword:"enum",params:{allowedValues: schema81.properties.acceptanceDisposition.anyOf[0].enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err97];
}
else {
vErrors.push(err97);
}
errors++;
}
var _valid4 = _errs97 === errors;
valid32 = valid32 || _valid4;
const _errs99 = errors;
if(data40 !== null){
const err98 = {instancePath:instancePath+"/acceptanceDisposition",schemaPath:"#/properties/acceptanceDisposition/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err98];
}
else {
vErrors.push(err98);
}
errors++;
}
var _valid4 = _errs99 === errors;
valid32 = valid32 || _valid4;
if(!valid32){
const err99 = {instancePath:instancePath+"/acceptanceDisposition",schemaPath:"#/properties/acceptanceDisposition/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err99];
}
else {
vErrors.push(err99);
}
errors++;
}
else {
errors = _errs96;
if(vErrors !== null){
if(_errs96){
vErrors.length = _errs96;
}
else {
vErrors = null;
}
}
}
}
if(data.executionCloseout !== undefined){
let data41 = data.executionCloseout;
if(typeof data41 !== "string"){
const err100 = {instancePath:instancePath+"/executionCloseout",schemaPath:"#/properties/executionCloseout/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err100];
}
else {
vErrors.push(err100);
}
errors++;
}
if(!((data41 === "CONFIRMED") || (data41 === "UNCONFIRMED"))){
const err101 = {instancePath:instancePath+"/executionCloseout",schemaPath:"#/properties/executionCloseout/enum",keyword:"enum",params:{allowedValues: schema81.properties.executionCloseout.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err101];
}
else {
vErrors.push(err101);
}
errors++;
}
}
if(data.candidateIntegrity !== undefined){
let data42 = data.candidateIntegrity;
if(typeof data42 !== "string"){
const err102 = {instancePath:instancePath+"/candidateIntegrity",schemaPath:"#/properties/candidateIntegrity/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err102];
}
else {
vErrors.push(err102);
}
errors++;
}
if(!(((data42 === "VERIFIED") || (data42 === "INVALID")) || (data42 === "UNKNOWN"))){
const err103 = {instancePath:instancePath+"/candidateIntegrity",schemaPath:"#/properties/candidateIntegrity/enum",keyword:"enum",params:{allowedValues: schema81.properties.candidateIntegrity.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err103];
}
else {
vErrors.push(err103);
}
errors++;
}
}
if(data.reviewerIdentity !== undefined){
let data43 = data.reviewerIdentity;
if(typeof data43 !== "string"){
const err104 = {instancePath:instancePath+"/reviewerIdentity",schemaPath:"#/properties/reviewerIdentity/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err104];
}
else {
vErrors.push(err104);
}
errors++;
}
if(!(((data43 === "VERIFIED") || (data43 === "INVALID")) || (data43 === "UNKNOWN"))){
const err105 = {instancePath:instancePath+"/reviewerIdentity",schemaPath:"#/properties/reviewerIdentity/enum",keyword:"enum",params:{allowedValues: schema81.properties.reviewerIdentity.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err105];
}
else {
vErrors.push(err105);
}
errors++;
}
}
}
else {
const err106 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err106];
}
else {
vErrors.push(err106);
}
errors++;
}
validate55.errors = vErrors;
return errors === 0;
}
validate55.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema88 = {"type":"object","properties":{"goalLineageId":{"type":"string","format":"uuid"},"authorizationGrantId":{"type":"string","format":"uuid"},"budgetScopeId":{"type":"string","format":"uuid"},"defectLineageId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"maxCalls":{"type":"integer","minimum":0},"maxAttempts":{"type":"integer","minimum":0},"usedAttempts":{"type":"integer","minimum":0},"usedCalls":{"type":"integer","minimum":0},"reservedCalls":{"type":"integer","minimum":0},"maxWallSeconds":{"type":"integer","minimum":0},"maxTasks":{"type":"integer","minimum":0},"maxArtifactBytes":{"$ref":"#/$defs/Seq"},"maxContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"maxCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]},"knownCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]},"currency":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"automaticReworkUsed":{"type":"integer","minimum":0},"automaticReworkLimit":{"type":"integer","const":2},"usedWallSeconds":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"reservedWallSeconds":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"reservedAttempts":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"usedTasks":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"reservedTasks":{"anyOf":[{"type":"integer","minimum":0},{"type":"null"}]},"usedArtifactBytes":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"reservedArtifactBytes":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"usedContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"reservedContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"reservedCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]}},"required":["goalLineageId","authorizationGrantId","budgetScopeId","defectLineageId","maxCalls","maxAttempts","usedAttempts","usedCalls","reservedCalls","maxWallSeconds","maxTasks","maxArtifactBytes","maxContextTokens","maxCost","knownCost","currency","automaticReworkUsed","automaticReworkLimit","usedWallSeconds","reservedWallSeconds","reservedAttempts","usedTasks","reservedTasks","usedArtifactBytes","reservedArtifactBytes","usedContextTokens","reservedContextTokens","reservedCost"],"additionalProperties":true,"description":"Unknown monetary amount is null, not zero; amounts use decimal text, never binary floating point."};
const pattern39 = new RegExp("^(0|[1-9][0-9]*)(\\.[0-9]+)?$", "u");

function validate59(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate59.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.goalLineageId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "goalLineageId"},message:"must have required property '"+"goalLineageId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.authorizationGrantId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "authorizationGrantId"},message:"must have required property '"+"authorizationGrantId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.budgetScopeId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "budgetScopeId"},message:"must have required property '"+"budgetScopeId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.defectLineageId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "defectLineageId"},message:"must have required property '"+"defectLineageId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.maxCalls === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxCalls"},message:"must have required property '"+"maxCalls"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.maxAttempts === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxAttempts"},message:"must have required property '"+"maxAttempts"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.usedAttempts === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "usedAttempts"},message:"must have required property '"+"usedAttempts"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.usedCalls === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "usedCalls"},message:"must have required property '"+"usedCalls"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.reservedCalls === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reservedCalls"},message:"must have required property '"+"reservedCalls"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.maxWallSeconds === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxWallSeconds"},message:"must have required property '"+"maxWallSeconds"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.maxTasks === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxTasks"},message:"must have required property '"+"maxTasks"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.maxArtifactBytes === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxArtifactBytes"},message:"must have required property '"+"maxArtifactBytes"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.maxContextTokens === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxContextTokens"},message:"must have required property '"+"maxContextTokens"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.maxCost === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxCost"},message:"must have required property '"+"maxCost"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.knownCost === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "knownCost"},message:"must have required property '"+"knownCost"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.currency === undefined){
const err15 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "currency"},message:"must have required property '"+"currency"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(data.automaticReworkUsed === undefined){
const err16 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "automaticReworkUsed"},message:"must have required property '"+"automaticReworkUsed"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.automaticReworkLimit === undefined){
const err17 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "automaticReworkLimit"},message:"must have required property '"+"automaticReworkLimit"+"'"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(data.usedWallSeconds === undefined){
const err18 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "usedWallSeconds"},message:"must have required property '"+"usedWallSeconds"+"'"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
if(data.reservedWallSeconds === undefined){
const err19 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reservedWallSeconds"},message:"must have required property '"+"reservedWallSeconds"+"'"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
if(data.reservedAttempts === undefined){
const err20 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reservedAttempts"},message:"must have required property '"+"reservedAttempts"+"'"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(data.usedTasks === undefined){
const err21 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "usedTasks"},message:"must have required property '"+"usedTasks"+"'"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(data.reservedTasks === undefined){
const err22 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reservedTasks"},message:"must have required property '"+"reservedTasks"+"'"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
if(data.usedArtifactBytes === undefined){
const err23 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "usedArtifactBytes"},message:"must have required property '"+"usedArtifactBytes"+"'"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
if(data.reservedArtifactBytes === undefined){
const err24 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reservedArtifactBytes"},message:"must have required property '"+"reservedArtifactBytes"+"'"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(data.usedContextTokens === undefined){
const err25 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "usedContextTokens"},message:"must have required property '"+"usedContextTokens"+"'"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(data.reservedContextTokens === undefined){
const err26 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reservedContextTokens"},message:"must have required property '"+"reservedContextTokens"+"'"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
if(data.reservedCost === undefined){
const err27 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reservedCost"},message:"must have required property '"+"reservedCost"+"'"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
if(data.goalLineageId !== undefined){
let data0 = data.goalLineageId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err28 = {instancePath:instancePath+"/goalLineageId",schemaPath:"#/properties/goalLineageId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
else {
const err29 = {instancePath:instancePath+"/goalLineageId",schemaPath:"#/properties/goalLineageId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
if(data.authorizationGrantId !== undefined){
let data1 = data.authorizationGrantId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err30 = {instancePath:instancePath+"/authorizationGrantId",schemaPath:"#/properties/authorizationGrantId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
else {
const err31 = {instancePath:instancePath+"/authorizationGrantId",schemaPath:"#/properties/authorizationGrantId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
if(data.budgetScopeId !== undefined){
let data2 = data.budgetScopeId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err32 = {instancePath:instancePath+"/budgetScopeId",schemaPath:"#/properties/budgetScopeId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/budgetScopeId",schemaPath:"#/properties/budgetScopeId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
if(data.defectLineageId !== undefined){
let data3 = data.defectLineageId;
const _errs9 = errors;
let valid1 = false;
const _errs10 = errors;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err34 = {instancePath:instancePath+"/defectLineageId",schemaPath:"#/properties/defectLineageId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
else {
const err35 = {instancePath:instancePath+"/defectLineageId",schemaPath:"#/properties/defectLineageId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
var _valid0 = _errs10 === errors;
valid1 = valid1 || _valid0;
const _errs12 = errors;
if(data3 !== null){
const err36 = {instancePath:instancePath+"/defectLineageId",schemaPath:"#/properties/defectLineageId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
var _valid0 = _errs12 === errors;
valid1 = valid1 || _valid0;
if(!valid1){
const err37 = {instancePath:instancePath+"/defectLineageId",schemaPath:"#/properties/defectLineageId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
else {
errors = _errs9;
if(vErrors !== null){
if(_errs9){
vErrors.length = _errs9;
}
else {
vErrors = null;
}
}
}
}
if(data.maxCalls !== undefined){
let data4 = data.maxCalls;
if(!(((typeof data4 == "number") && (!(data4 % 1) && !isNaN(data4))) && (isFinite(data4)))){
const err38 = {instancePath:instancePath+"/maxCalls",schemaPath:"#/properties/maxCalls/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
if((typeof data4 == "number") && (isFinite(data4))){
if(data4 < 0 || isNaN(data4)){
const err39 = {instancePath:instancePath+"/maxCalls",schemaPath:"#/properties/maxCalls/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
}
}
if(data.maxAttempts !== undefined){
let data5 = data.maxAttempts;
if(!(((typeof data5 == "number") && (!(data5 % 1) && !isNaN(data5))) && (isFinite(data5)))){
const err40 = {instancePath:instancePath+"/maxAttempts",schemaPath:"#/properties/maxAttempts/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
if((typeof data5 == "number") && (isFinite(data5))){
if(data5 < 0 || isNaN(data5)){
const err41 = {instancePath:instancePath+"/maxAttempts",schemaPath:"#/properties/maxAttempts/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
}
}
if(data.usedAttempts !== undefined){
let data6 = data.usedAttempts;
if(!(((typeof data6 == "number") && (!(data6 % 1) && !isNaN(data6))) && (isFinite(data6)))){
const err42 = {instancePath:instancePath+"/usedAttempts",schemaPath:"#/properties/usedAttempts/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
if((typeof data6 == "number") && (isFinite(data6))){
if(data6 < 0 || isNaN(data6)){
const err43 = {instancePath:instancePath+"/usedAttempts",schemaPath:"#/properties/usedAttempts/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
}
}
if(data.usedCalls !== undefined){
let data7 = data.usedCalls;
if(!(((typeof data7 == "number") && (!(data7 % 1) && !isNaN(data7))) && (isFinite(data7)))){
const err44 = {instancePath:instancePath+"/usedCalls",schemaPath:"#/properties/usedCalls/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
if((typeof data7 == "number") && (isFinite(data7))){
if(data7 < 0 || isNaN(data7)){
const err45 = {instancePath:instancePath+"/usedCalls",schemaPath:"#/properties/usedCalls/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
}
}
if(data.reservedCalls !== undefined){
let data8 = data.reservedCalls;
if(!(((typeof data8 == "number") && (!(data8 % 1) && !isNaN(data8))) && (isFinite(data8)))){
const err46 = {instancePath:instancePath+"/reservedCalls",schemaPath:"#/properties/reservedCalls/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
if((typeof data8 == "number") && (isFinite(data8))){
if(data8 < 0 || isNaN(data8)){
const err47 = {instancePath:instancePath+"/reservedCalls",schemaPath:"#/properties/reservedCalls/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
}
}
if(data.maxWallSeconds !== undefined){
let data9 = data.maxWallSeconds;
if(!(((typeof data9 == "number") && (!(data9 % 1) && !isNaN(data9))) && (isFinite(data9)))){
const err48 = {instancePath:instancePath+"/maxWallSeconds",schemaPath:"#/properties/maxWallSeconds/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
if((typeof data9 == "number") && (isFinite(data9))){
if(data9 < 0 || isNaN(data9)){
const err49 = {instancePath:instancePath+"/maxWallSeconds",schemaPath:"#/properties/maxWallSeconds/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
}
}
if(data.maxTasks !== undefined){
let data10 = data.maxTasks;
if(!(((typeof data10 == "number") && (!(data10 % 1) && !isNaN(data10))) && (isFinite(data10)))){
const err50 = {instancePath:instancePath+"/maxTasks",schemaPath:"#/properties/maxTasks/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
if((typeof data10 == "number") && (isFinite(data10))){
if(data10 < 0 || isNaN(data10)){
const err51 = {instancePath:instancePath+"/maxTasks",schemaPath:"#/properties/maxTasks/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
}
if(data.maxArtifactBytes !== undefined){
let data11 = data.maxArtifactBytes;
if(typeof data11 === "string"){
if(!pattern5.test(data11)){
const err52 = {instancePath:instancePath+"/maxArtifactBytes",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
}
else {
const err53 = {instancePath:instancePath+"/maxArtifactBytes",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
}
if(data.maxContextTokens !== undefined){
let data12 = data.maxContextTokens;
const _errs32 = errors;
let valid3 = false;
const _errs33 = errors;
if(typeof data12 === "string"){
if(!pattern5.test(data12)){
const err54 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
}
else {
const err55 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
var _valid1 = _errs33 === errors;
valid3 = valid3 || _valid1;
const _errs36 = errors;
if(data12 !== null){
const err56 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/properties/maxContextTokens/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
var _valid1 = _errs36 === errors;
valid3 = valid3 || _valid1;
if(!valid3){
const err57 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/properties/maxContextTokens/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err57];
}
else {
vErrors.push(err57);
}
errors++;
}
else {
errors = _errs32;
if(vErrors !== null){
if(_errs32){
vErrors.length = _errs32;
}
else {
vErrors = null;
}
}
}
}
if(data.maxCost !== undefined){
let data13 = data.maxCost;
const _errs39 = errors;
let valid5 = false;
const _errs40 = errors;
if(typeof data13 === "string"){
if(!pattern39.test(data13)){
const err58 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf/0/pattern",keyword:"pattern",params:{pattern: "^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},message:"must match pattern \""+"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"+"\""};
if(vErrors === null){
vErrors = [err58];
}
else {
vErrors.push(err58);
}
errors++;
}
}
else {
const err59 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err59];
}
else {
vErrors.push(err59);
}
errors++;
}
var _valid2 = _errs40 === errors;
valid5 = valid5 || _valid2;
const _errs42 = errors;
if(data13 !== null){
const err60 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err60];
}
else {
vErrors.push(err60);
}
errors++;
}
var _valid2 = _errs42 === errors;
valid5 = valid5 || _valid2;
if(!valid5){
const err61 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err61];
}
else {
vErrors.push(err61);
}
errors++;
}
else {
errors = _errs39;
if(vErrors !== null){
if(_errs39){
vErrors.length = _errs39;
}
else {
vErrors = null;
}
}
}
}
if(data.knownCost !== undefined){
let data14 = data.knownCost;
const _errs45 = errors;
let valid6 = false;
const _errs46 = errors;
if(typeof data14 === "string"){
if(!pattern39.test(data14)){
const err62 = {instancePath:instancePath+"/knownCost",schemaPath:"#/properties/knownCost/anyOf/0/pattern",keyword:"pattern",params:{pattern: "^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},message:"must match pattern \""+"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"+"\""};
if(vErrors === null){
vErrors = [err62];
}
else {
vErrors.push(err62);
}
errors++;
}
}
else {
const err63 = {instancePath:instancePath+"/knownCost",schemaPath:"#/properties/knownCost/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err63];
}
else {
vErrors.push(err63);
}
errors++;
}
var _valid3 = _errs46 === errors;
valid6 = valid6 || _valid3;
const _errs48 = errors;
if(data14 !== null){
const err64 = {instancePath:instancePath+"/knownCost",schemaPath:"#/properties/knownCost/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err64];
}
else {
vErrors.push(err64);
}
errors++;
}
var _valid3 = _errs48 === errors;
valid6 = valid6 || _valid3;
if(!valid6){
const err65 = {instancePath:instancePath+"/knownCost",schemaPath:"#/properties/knownCost/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err65];
}
else {
vErrors.push(err65);
}
errors++;
}
else {
errors = _errs45;
if(vErrors !== null){
if(_errs45){
vErrors.length = _errs45;
}
else {
vErrors = null;
}
}
}
}
if(data.currency !== undefined){
let data15 = data.currency;
const _errs51 = errors;
let valid7 = false;
const _errs52 = errors;
if(typeof data15 === "string"){
if(func1(data15) > 4096){
const err66 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err66];
}
else {
vErrors.push(err66);
}
errors++;
}
if(func1(data15) < 1){
const err67 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err67];
}
else {
vErrors.push(err67);
}
errors++;
}
}
else {
const err68 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err68];
}
else {
vErrors.push(err68);
}
errors++;
}
var _valid4 = _errs52 === errors;
valid7 = valid7 || _valid4;
const _errs54 = errors;
if(data15 !== null){
const err69 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err69];
}
else {
vErrors.push(err69);
}
errors++;
}
var _valid4 = _errs54 === errors;
valid7 = valid7 || _valid4;
if(!valid7){
const err70 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err70];
}
else {
vErrors.push(err70);
}
errors++;
}
else {
errors = _errs51;
if(vErrors !== null){
if(_errs51){
vErrors.length = _errs51;
}
else {
vErrors = null;
}
}
}
}
if(data.automaticReworkUsed !== undefined){
let data16 = data.automaticReworkUsed;
if(!(((typeof data16 == "number") && (!(data16 % 1) && !isNaN(data16))) && (isFinite(data16)))){
const err71 = {instancePath:instancePath+"/automaticReworkUsed",schemaPath:"#/properties/automaticReworkUsed/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err71];
}
else {
vErrors.push(err71);
}
errors++;
}
if((typeof data16 == "number") && (isFinite(data16))){
if(data16 < 0 || isNaN(data16)){
const err72 = {instancePath:instancePath+"/automaticReworkUsed",schemaPath:"#/properties/automaticReworkUsed/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err72];
}
else {
vErrors.push(err72);
}
errors++;
}
}
}
if(data.automaticReworkLimit !== undefined){
let data17 = data.automaticReworkLimit;
if(!(((typeof data17 == "number") && (!(data17 % 1) && !isNaN(data17))) && (isFinite(data17)))){
const err73 = {instancePath:instancePath+"/automaticReworkLimit",schemaPath:"#/properties/automaticReworkLimit/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err73];
}
else {
vErrors.push(err73);
}
errors++;
}
if(2 !== data17){
const err74 = {instancePath:instancePath+"/automaticReworkLimit",schemaPath:"#/properties/automaticReworkLimit/const",keyword:"const",params:{allowedValue: 2},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err74];
}
else {
vErrors.push(err74);
}
errors++;
}
}
if(data.usedWallSeconds !== undefined){
let data18 = data.usedWallSeconds;
const _errs61 = errors;
let valid8 = false;
const _errs62 = errors;
if(!(((typeof data18 == "number") && (!(data18 % 1) && !isNaN(data18))) && (isFinite(data18)))){
const err75 = {instancePath:instancePath+"/usedWallSeconds",schemaPath:"#/properties/usedWallSeconds/anyOf/0/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err75];
}
else {
vErrors.push(err75);
}
errors++;
}
if((typeof data18 == "number") && (isFinite(data18))){
if(data18 < 0 || isNaN(data18)){
const err76 = {instancePath:instancePath+"/usedWallSeconds",schemaPath:"#/properties/usedWallSeconds/anyOf/0/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err76];
}
else {
vErrors.push(err76);
}
errors++;
}
}
var _valid5 = _errs62 === errors;
valid8 = valid8 || _valid5;
const _errs64 = errors;
if(data18 !== null){
const err77 = {instancePath:instancePath+"/usedWallSeconds",schemaPath:"#/properties/usedWallSeconds/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err77];
}
else {
vErrors.push(err77);
}
errors++;
}
var _valid5 = _errs64 === errors;
valid8 = valid8 || _valid5;
if(!valid8){
const err78 = {instancePath:instancePath+"/usedWallSeconds",schemaPath:"#/properties/usedWallSeconds/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err78];
}
else {
vErrors.push(err78);
}
errors++;
}
else {
errors = _errs61;
if(vErrors !== null){
if(_errs61){
vErrors.length = _errs61;
}
else {
vErrors = null;
}
}
}
}
if(data.reservedWallSeconds !== undefined){
let data19 = data.reservedWallSeconds;
const _errs67 = errors;
let valid9 = false;
const _errs68 = errors;
if(!(((typeof data19 == "number") && (!(data19 % 1) && !isNaN(data19))) && (isFinite(data19)))){
const err79 = {instancePath:instancePath+"/reservedWallSeconds",schemaPath:"#/properties/reservedWallSeconds/anyOf/0/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err79];
}
else {
vErrors.push(err79);
}
errors++;
}
if((typeof data19 == "number") && (isFinite(data19))){
if(data19 < 0 || isNaN(data19)){
const err80 = {instancePath:instancePath+"/reservedWallSeconds",schemaPath:"#/properties/reservedWallSeconds/anyOf/0/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err80];
}
else {
vErrors.push(err80);
}
errors++;
}
}
var _valid6 = _errs68 === errors;
valid9 = valid9 || _valid6;
const _errs70 = errors;
if(data19 !== null){
const err81 = {instancePath:instancePath+"/reservedWallSeconds",schemaPath:"#/properties/reservedWallSeconds/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err81];
}
else {
vErrors.push(err81);
}
errors++;
}
var _valid6 = _errs70 === errors;
valid9 = valid9 || _valid6;
if(!valid9){
const err82 = {instancePath:instancePath+"/reservedWallSeconds",schemaPath:"#/properties/reservedWallSeconds/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err82];
}
else {
vErrors.push(err82);
}
errors++;
}
else {
errors = _errs67;
if(vErrors !== null){
if(_errs67){
vErrors.length = _errs67;
}
else {
vErrors = null;
}
}
}
}
if(data.reservedAttempts !== undefined){
let data20 = data.reservedAttempts;
const _errs73 = errors;
let valid10 = false;
const _errs74 = errors;
if(!(((typeof data20 == "number") && (!(data20 % 1) && !isNaN(data20))) && (isFinite(data20)))){
const err83 = {instancePath:instancePath+"/reservedAttempts",schemaPath:"#/properties/reservedAttempts/anyOf/0/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err83];
}
else {
vErrors.push(err83);
}
errors++;
}
if((typeof data20 == "number") && (isFinite(data20))){
if(data20 < 0 || isNaN(data20)){
const err84 = {instancePath:instancePath+"/reservedAttempts",schemaPath:"#/properties/reservedAttempts/anyOf/0/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err84];
}
else {
vErrors.push(err84);
}
errors++;
}
}
var _valid7 = _errs74 === errors;
valid10 = valid10 || _valid7;
const _errs76 = errors;
if(data20 !== null){
const err85 = {instancePath:instancePath+"/reservedAttempts",schemaPath:"#/properties/reservedAttempts/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err85];
}
else {
vErrors.push(err85);
}
errors++;
}
var _valid7 = _errs76 === errors;
valid10 = valid10 || _valid7;
if(!valid10){
const err86 = {instancePath:instancePath+"/reservedAttempts",schemaPath:"#/properties/reservedAttempts/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err86];
}
else {
vErrors.push(err86);
}
errors++;
}
else {
errors = _errs73;
if(vErrors !== null){
if(_errs73){
vErrors.length = _errs73;
}
else {
vErrors = null;
}
}
}
}
if(data.usedTasks !== undefined){
let data21 = data.usedTasks;
const _errs79 = errors;
let valid11 = false;
const _errs80 = errors;
if(!(((typeof data21 == "number") && (!(data21 % 1) && !isNaN(data21))) && (isFinite(data21)))){
const err87 = {instancePath:instancePath+"/usedTasks",schemaPath:"#/properties/usedTasks/anyOf/0/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err87];
}
else {
vErrors.push(err87);
}
errors++;
}
if((typeof data21 == "number") && (isFinite(data21))){
if(data21 < 0 || isNaN(data21)){
const err88 = {instancePath:instancePath+"/usedTasks",schemaPath:"#/properties/usedTasks/anyOf/0/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err88];
}
else {
vErrors.push(err88);
}
errors++;
}
}
var _valid8 = _errs80 === errors;
valid11 = valid11 || _valid8;
const _errs82 = errors;
if(data21 !== null){
const err89 = {instancePath:instancePath+"/usedTasks",schemaPath:"#/properties/usedTasks/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err89];
}
else {
vErrors.push(err89);
}
errors++;
}
var _valid8 = _errs82 === errors;
valid11 = valid11 || _valid8;
if(!valid11){
const err90 = {instancePath:instancePath+"/usedTasks",schemaPath:"#/properties/usedTasks/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err90];
}
else {
vErrors.push(err90);
}
errors++;
}
else {
errors = _errs79;
if(vErrors !== null){
if(_errs79){
vErrors.length = _errs79;
}
else {
vErrors = null;
}
}
}
}
if(data.reservedTasks !== undefined){
let data22 = data.reservedTasks;
const _errs85 = errors;
let valid12 = false;
const _errs86 = errors;
if(!(((typeof data22 == "number") && (!(data22 % 1) && !isNaN(data22))) && (isFinite(data22)))){
const err91 = {instancePath:instancePath+"/reservedTasks",schemaPath:"#/properties/reservedTasks/anyOf/0/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err91];
}
else {
vErrors.push(err91);
}
errors++;
}
if((typeof data22 == "number") && (isFinite(data22))){
if(data22 < 0 || isNaN(data22)){
const err92 = {instancePath:instancePath+"/reservedTasks",schemaPath:"#/properties/reservedTasks/anyOf/0/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err92];
}
else {
vErrors.push(err92);
}
errors++;
}
}
var _valid9 = _errs86 === errors;
valid12 = valid12 || _valid9;
const _errs88 = errors;
if(data22 !== null){
const err93 = {instancePath:instancePath+"/reservedTasks",schemaPath:"#/properties/reservedTasks/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err93];
}
else {
vErrors.push(err93);
}
errors++;
}
var _valid9 = _errs88 === errors;
valid12 = valid12 || _valid9;
if(!valid12){
const err94 = {instancePath:instancePath+"/reservedTasks",schemaPath:"#/properties/reservedTasks/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err94];
}
else {
vErrors.push(err94);
}
errors++;
}
else {
errors = _errs85;
if(vErrors !== null){
if(_errs85){
vErrors.length = _errs85;
}
else {
vErrors = null;
}
}
}
}
if(data.usedArtifactBytes !== undefined){
let data23 = data.usedArtifactBytes;
const _errs91 = errors;
let valid13 = false;
const _errs92 = errors;
if(typeof data23 === "string"){
if(!pattern5.test(data23)){
const err95 = {instancePath:instancePath+"/usedArtifactBytes",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err95];
}
else {
vErrors.push(err95);
}
errors++;
}
}
else {
const err96 = {instancePath:instancePath+"/usedArtifactBytes",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err96];
}
else {
vErrors.push(err96);
}
errors++;
}
var _valid10 = _errs92 === errors;
valid13 = valid13 || _valid10;
const _errs95 = errors;
if(data23 !== null){
const err97 = {instancePath:instancePath+"/usedArtifactBytes",schemaPath:"#/properties/usedArtifactBytes/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err97];
}
else {
vErrors.push(err97);
}
errors++;
}
var _valid10 = _errs95 === errors;
valid13 = valid13 || _valid10;
if(!valid13){
const err98 = {instancePath:instancePath+"/usedArtifactBytes",schemaPath:"#/properties/usedArtifactBytes/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err98];
}
else {
vErrors.push(err98);
}
errors++;
}
else {
errors = _errs91;
if(vErrors !== null){
if(_errs91){
vErrors.length = _errs91;
}
else {
vErrors = null;
}
}
}
}
if(data.reservedArtifactBytes !== undefined){
let data24 = data.reservedArtifactBytes;
const _errs98 = errors;
let valid15 = false;
const _errs99 = errors;
if(typeof data24 === "string"){
if(!pattern5.test(data24)){
const err99 = {instancePath:instancePath+"/reservedArtifactBytes",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err99];
}
else {
vErrors.push(err99);
}
errors++;
}
}
else {
const err100 = {instancePath:instancePath+"/reservedArtifactBytes",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err100];
}
else {
vErrors.push(err100);
}
errors++;
}
var _valid11 = _errs99 === errors;
valid15 = valid15 || _valid11;
const _errs102 = errors;
if(data24 !== null){
const err101 = {instancePath:instancePath+"/reservedArtifactBytes",schemaPath:"#/properties/reservedArtifactBytes/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err101];
}
else {
vErrors.push(err101);
}
errors++;
}
var _valid11 = _errs102 === errors;
valid15 = valid15 || _valid11;
if(!valid15){
const err102 = {instancePath:instancePath+"/reservedArtifactBytes",schemaPath:"#/properties/reservedArtifactBytes/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err102];
}
else {
vErrors.push(err102);
}
errors++;
}
else {
errors = _errs98;
if(vErrors !== null){
if(_errs98){
vErrors.length = _errs98;
}
else {
vErrors = null;
}
}
}
}
if(data.usedContextTokens !== undefined){
let data25 = data.usedContextTokens;
const _errs105 = errors;
let valid17 = false;
const _errs106 = errors;
if(typeof data25 === "string"){
if(!pattern5.test(data25)){
const err103 = {instancePath:instancePath+"/usedContextTokens",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err103];
}
else {
vErrors.push(err103);
}
errors++;
}
}
else {
const err104 = {instancePath:instancePath+"/usedContextTokens",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err104];
}
else {
vErrors.push(err104);
}
errors++;
}
var _valid12 = _errs106 === errors;
valid17 = valid17 || _valid12;
const _errs109 = errors;
if(data25 !== null){
const err105 = {instancePath:instancePath+"/usedContextTokens",schemaPath:"#/properties/usedContextTokens/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err105];
}
else {
vErrors.push(err105);
}
errors++;
}
var _valid12 = _errs109 === errors;
valid17 = valid17 || _valid12;
if(!valid17){
const err106 = {instancePath:instancePath+"/usedContextTokens",schemaPath:"#/properties/usedContextTokens/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err106];
}
else {
vErrors.push(err106);
}
errors++;
}
else {
errors = _errs105;
if(vErrors !== null){
if(_errs105){
vErrors.length = _errs105;
}
else {
vErrors = null;
}
}
}
}
if(data.reservedContextTokens !== undefined){
let data26 = data.reservedContextTokens;
const _errs112 = errors;
let valid19 = false;
const _errs113 = errors;
if(typeof data26 === "string"){
if(!pattern5.test(data26)){
const err107 = {instancePath:instancePath+"/reservedContextTokens",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err107];
}
else {
vErrors.push(err107);
}
errors++;
}
}
else {
const err108 = {instancePath:instancePath+"/reservedContextTokens",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err108];
}
else {
vErrors.push(err108);
}
errors++;
}
var _valid13 = _errs113 === errors;
valid19 = valid19 || _valid13;
const _errs116 = errors;
if(data26 !== null){
const err109 = {instancePath:instancePath+"/reservedContextTokens",schemaPath:"#/properties/reservedContextTokens/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err109];
}
else {
vErrors.push(err109);
}
errors++;
}
var _valid13 = _errs116 === errors;
valid19 = valid19 || _valid13;
if(!valid19){
const err110 = {instancePath:instancePath+"/reservedContextTokens",schemaPath:"#/properties/reservedContextTokens/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err110];
}
else {
vErrors.push(err110);
}
errors++;
}
else {
errors = _errs112;
if(vErrors !== null){
if(_errs112){
vErrors.length = _errs112;
}
else {
vErrors = null;
}
}
}
}
if(data.reservedCost !== undefined){
let data27 = data.reservedCost;
const _errs119 = errors;
let valid21 = false;
const _errs120 = errors;
if(typeof data27 === "string"){
if(!pattern39.test(data27)){
const err111 = {instancePath:instancePath+"/reservedCost",schemaPath:"#/properties/reservedCost/anyOf/0/pattern",keyword:"pattern",params:{pattern: "^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},message:"must match pattern \""+"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"+"\""};
if(vErrors === null){
vErrors = [err111];
}
else {
vErrors.push(err111);
}
errors++;
}
}
else {
const err112 = {instancePath:instancePath+"/reservedCost",schemaPath:"#/properties/reservedCost/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err112];
}
else {
vErrors.push(err112);
}
errors++;
}
var _valid14 = _errs120 === errors;
valid21 = valid21 || _valid14;
const _errs122 = errors;
if(data27 !== null){
const err113 = {instancePath:instancePath+"/reservedCost",schemaPath:"#/properties/reservedCost/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err113];
}
else {
vErrors.push(err113);
}
errors++;
}
var _valid14 = _errs122 === errors;
valid21 = valid21 || _valid14;
if(!valid21){
const err114 = {instancePath:instancePath+"/reservedCost",schemaPath:"#/properties/reservedCost/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err114];
}
else {
vErrors.push(err114);
}
errors++;
}
else {
errors = _errs119;
if(vErrors !== null){
if(_errs119){
vErrors.length = _errs119;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err115 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err115];
}
else {
vErrors.push(err115);
}
errors++;
}
validate59.errors = vErrors;
return errors === 0;
}
validate59.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate24(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate24.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs0 = errors;
let valid0 = false;
let passing0 = null;
const _errs1 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err0 = {instancePath,schemaPath:"#/oneOf/0/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.value === undefined){
const err1 = {instancePath,schemaPath:"#/oneOf/0/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.kind !== undefined){
if("WORKFLOW" !== data.kind){
const err2 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/0/properties/kind/const",keyword:"const",params:{allowedValue: "WORKFLOW"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate25(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate25.errors : vErrors.concat(validate25.errors);
errors = vErrors.length;
}
}
}
else {
const err3 = {instancePath,schemaPath:"#/oneOf/0/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
var _valid0 = _errs1 === errors;
if(_valid0){
valid0 = true;
passing0 = 0;
var props0 = true;
}
const _errs6 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err4 = {instancePath,schemaPath:"#/oneOf/1/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.value === undefined){
const err5 = {instancePath,schemaPath:"#/oneOf/1/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.kind !== undefined){
if("TASK" !== data.kind){
const err6 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/1/properties/kind/const",keyword:"const",params:{allowedValue: "TASK"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate29(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate29.errors : vErrors.concat(validate29.errors);
errors = vErrors.length;
}
}
}
else {
const err7 = {instancePath,schemaPath:"#/oneOf/1/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
var _valid0 = _errs6 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 1];
}
else {
if(_valid0){
valid0 = true;
passing0 = 1;
if(props0 !== true){
props0 = true;
}
}
const _errs11 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err8 = {instancePath,schemaPath:"#/oneOf/2/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.value === undefined){
const err9 = {instancePath,schemaPath:"#/oneOf/2/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.kind !== undefined){
if("ATTEMPT" !== data.kind){
const err10 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/2/properties/kind/const",keyword:"const",params:{allowedValue: "ATTEMPT"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate32(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate32.errors : vErrors.concat(validate32.errors);
errors = vErrors.length;
}
}
}
else {
const err11 = {instancePath,schemaPath:"#/oneOf/2/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
var _valid0 = _errs11 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 2];
}
else {
if(_valid0){
valid0 = true;
passing0 = 2;
if(props0 !== true){
props0 = true;
}
}
const _errs16 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err12 = {instancePath,schemaPath:"#/oneOf/3/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.value === undefined){
const err13 = {instancePath,schemaPath:"#/oneOf/3/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.kind !== undefined){
if("TURN" !== data.kind){
const err14 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/3/properties/kind/const",keyword:"const",params:{allowedValue: "TURN"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate36(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate36.errors : vErrors.concat(validate36.errors);
errors = vErrors.length;
}
}
}
else {
const err15 = {instancePath,schemaPath:"#/oneOf/3/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
var _valid0 = _errs16 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 3];
}
else {
if(_valid0){
valid0 = true;
passing0 = 3;
if(props0 !== true){
props0 = true;
}
}
const _errs21 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err16 = {instancePath,schemaPath:"#/oneOf/4/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.value === undefined){
const err17 = {instancePath,schemaPath:"#/oneOf/4/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(data.kind !== undefined){
if("BINDING" !== data.kind){
const err18 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/4/properties/kind/const",keyword:"const",params:{allowedValue: "BINDING"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate38(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate38.errors : vErrors.concat(validate38.errors);
errors = vErrors.length;
}
}
}
else {
const err19 = {instancePath,schemaPath:"#/oneOf/4/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
var _valid0 = _errs21 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 4];
}
else {
if(_valid0){
valid0 = true;
passing0 = 4;
if(props0 !== true){
props0 = true;
}
}
const _errs26 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err20 = {instancePath,schemaPath:"#/oneOf/5/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(data.value === undefined){
const err21 = {instancePath,schemaPath:"#/oneOf/5/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(data.kind !== undefined){
if("PROFILE" !== data.kind){
const err22 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/5/properties/kind/const",keyword:"const",params:{allowedValue: "PROFILE"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate40(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate40.errors : vErrors.concat(validate40.errors);
errors = vErrors.length;
}
}
}
else {
const err23 = {instancePath,schemaPath:"#/oneOf/5/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
var _valid0 = _errs26 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 5];
}
else {
if(_valid0){
valid0 = true;
passing0 = 5;
if(props0 !== true){
props0 = true;
}
}
const _errs31 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err24 = {instancePath,schemaPath:"#/oneOf/6/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(data.value === undefined){
const err25 = {instancePath,schemaPath:"#/oneOf/6/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(data.kind !== undefined){
if("WORKSPACE" !== data.kind){
const err26 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/6/properties/kind/const",keyword:"const",params:{allowedValue: "WORKSPACE"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate42(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate42.errors : vErrors.concat(validate42.errors);
errors = vErrors.length;
}
}
}
else {
const err27 = {instancePath,schemaPath:"#/oneOf/6/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
var _valid0 = _errs31 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 6];
}
else {
if(_valid0){
valid0 = true;
passing0 = 6;
if(props0 !== true){
props0 = true;
}
}
const _errs36 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err28 = {instancePath,schemaPath:"#/oneOf/7/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
if(data.value === undefined){
const err29 = {instancePath,schemaPath:"#/oneOf/7/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
if(data.kind !== undefined){
if("DELIVERY" !== data.kind){
const err30 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/7/properties/kind/const",keyword:"const",params:{allowedValue: "DELIVERY"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate44(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate44.errors : vErrors.concat(validate44.errors);
errors = vErrors.length;
}
}
}
else {
const err31 = {instancePath,schemaPath:"#/oneOf/7/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
var _valid0 = _errs36 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 7];
}
else {
if(_valid0){
valid0 = true;
passing0 = 7;
if(props0 !== true){
props0 = true;
}
}
const _errs41 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err32 = {instancePath,schemaPath:"#/oneOf/8/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
if(data.value === undefined){
const err33 = {instancePath,schemaPath:"#/oneOf/8/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
if(data.kind !== undefined){
if("QUESTION" !== data.kind){
const err34 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/8/properties/kind/const",keyword:"const",params:{allowedValue: "QUESTION"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate48(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate48.errors : vErrors.concat(validate48.errors);
errors = vErrors.length;
}
}
}
else {
const err35 = {instancePath,schemaPath:"#/oneOf/8/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
var _valid0 = _errs41 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 8];
}
else {
if(_valid0){
valid0 = true;
passing0 = 8;
if(props0 !== true){
props0 = true;
}
}
const _errs46 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err36 = {instancePath,schemaPath:"#/oneOf/9/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
if(data.value === undefined){
const err37 = {instancePath,schemaPath:"#/oneOf/9/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
if(data.kind !== undefined){
if("NATIVE_DECISION" !== data.kind){
const err38 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/9/properties/kind/const",keyword:"const",params:{allowedValue: "NATIVE_DECISION"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate51(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate51.errors : vErrors.concat(validate51.errors);
errors = vErrors.length;
}
}
}
else {
const err39 = {instancePath,schemaPath:"#/oneOf/9/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
var _valid0 = _errs46 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 9];
}
else {
if(_valid0){
valid0 = true;
passing0 = 9;
if(props0 !== true){
props0 = true;
}
}
const _errs51 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err40 = {instancePath,schemaPath:"#/oneOf/10/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
if(data.value === undefined){
const err41 = {instancePath,schemaPath:"#/oneOf/10/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
if(data.kind !== undefined){
if("CANDIDATE" !== data.kind){
const err42 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/10/properties/kind/const",keyword:"const",params:{allowedValue: "CANDIDATE"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate53(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate53.errors : vErrors.concat(validate53.errors);
errors = vErrors.length;
}
}
}
else {
const err43 = {instancePath,schemaPath:"#/oneOf/10/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
var _valid0 = _errs51 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 10];
}
else {
if(_valid0){
valid0 = true;
passing0 = 10;
if(props0 !== true){
props0 = true;
}
}
const _errs56 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err44 = {instancePath,schemaPath:"#/oneOf/11/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
if(data.value === undefined){
const err45 = {instancePath,schemaPath:"#/oneOf/11/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
if(data.kind !== undefined){
if("REVIEW" !== data.kind){
const err46 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/11/properties/kind/const",keyword:"const",params:{allowedValue: "REVIEW"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate55(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate55.errors : vErrors.concat(validate55.errors);
errors = vErrors.length;
}
}
}
else {
const err47 = {instancePath,schemaPath:"#/oneOf/11/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
var _valid0 = _errs56 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 11];
}
else {
if(_valid0){
valid0 = true;
passing0 = 11;
if(props0 !== true){
props0 = true;
}
}
const _errs61 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.kind === undefined){
const err48 = {instancePath,schemaPath:"#/oneOf/12/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
if(data.value === undefined){
const err49 = {instancePath,schemaPath:"#/oneOf/12/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
if(data.kind !== undefined){
if("BUDGET" !== data.kind){
const err50 = {instancePath:instancePath+"/kind",schemaPath:"#/oneOf/12/properties/kind/const",keyword:"const",params:{allowedValue: "BUDGET"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate59(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate59.errors : vErrors.concat(validate59.errors);
errors = vErrors.length;
}
}
}
else {
const err51 = {instancePath,schemaPath:"#/oneOf/12/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
var _valid0 = _errs61 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 12];
}
else {
if(_valid0){
valid0 = true;
passing0 = 12;
if(props0 !== true){
props0 = true;
}
}
}
}
}
}
}
}
}
}
}
}
}
}
if(!valid0){
const err52 = {instancePath,schemaPath:"#/oneOf",keyword:"oneOf",params:{passingSchemas: passing0},message:"must match exactly one schema in oneOf"};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
else {
errors = _errs0;
if(vErrors !== null){
if(_errs0){
vErrors.length = _errs0;
}
else {
vErrors = null;
}
}
}
validate24.errors = vErrors;
evaluated0.props = props0;
return errors === 0;
}
validate24.evaluated = {"dynamicProps":true,"dynamicItems":false};


function validate23(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate23.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.complete === undefined) && (missing0 = "complete")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.complete !== undefined){
if(true !== data.complete){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.nextCursor !== undefined){
if(data.nextCursor !== null){
const err2 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/then/properties/nextCursor/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.nextCursor = true;
props0.complete = true;
}
ifClause0 = "then";
}
else {
const _errs8 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.nextCursor !== undefined){
let data2 = data.nextCursor;
if(typeof data2 === "string"){
if(func1(data2) > 4096){
const err3 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/else/properties/nextCursor/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(func1(data2) < 1){
const err4 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/else/properties/nextCursor/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
else {
const err5 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/else/properties/nextCursor/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
}
var _valid0 = _errs8 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.nextCursor = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err6 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.hostId === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostId"},message:"must have required property '"+"hostId"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.workflowId === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.snapshotId === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "snapshotId"},message:"must have required property '"+"snapshotId"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.appliedWorkflowSeq === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "appliedWorkflowSeq"},message:"must have required property '"+"appliedWorkflowSeq"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.coverage === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "coverage"},message:"must have required property '"+"coverage"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.items === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "items"},message:"must have required property '"+"items"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.complete === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "complete"},message:"must have required property '"+"complete"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.nextCursor === undefined){
const err15 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "nextCursor"},message:"must have required property '"+"nextCursor"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(data.expiresAt === undefined){
const err16 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expiresAt"},message:"must have required property '"+"expiresAt"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err17 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
if(data.hostId !== undefined){
let data4 = data.hostId;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err18 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
else {
const err19 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
if(data.workflowId !== undefined){
let data5 = data.workflowId;
if(typeof data5 === "string"){
if(!(formats0.test(data5))){
const err20 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
else {
const err21 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
if(data.snapshotId !== undefined){
let data6 = data.snapshotId;
if(typeof data6 === "string"){
if(!(formats0.test(data6))){
const err22 = {instancePath:instancePath+"/snapshotId",schemaPath:"#/properties/snapshotId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
else {
const err23 = {instancePath:instancePath+"/snapshotId",schemaPath:"#/properties/snapshotId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
if(data.appliedWorkflowSeq !== undefined){
let data7 = data.appliedWorkflowSeq;
if(typeof data7 === "string"){
if(!pattern5.test(data7)){
const err24 = {instancePath:instancePath+"/appliedWorkflowSeq",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
else {
const err25 = {instancePath:instancePath+"/appliedWorkflowSeq",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
if(data.coverage !== undefined){
let data8 = data.coverage;
if(Array.isArray(data8)){
if(data8.length < 1){
const err26 = {instancePath:instancePath+"/coverage",schemaPath:"#/properties/coverage/minItems",keyword:"minItems",params:{limit: 1},message:"must NOT have fewer than 1 items"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
const len0 = data8.length;
for(let i0=0; i0<len0; i0++){
let data9 = data8[i0];
if(typeof data9 !== "string"){
const err27 = {instancePath:instancePath+"/coverage/" + i0,schemaPath:"#/properties/coverage/items/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
if(!(((((((((((((data9 === "WORKFLOW") || (data9 === "TASK")) || (data9 === "ATTEMPT")) || (data9 === "TURN")) || (data9 === "BINDING")) || (data9 === "PROFILE")) || (data9 === "WORKSPACE")) || (data9 === "DELIVERY")) || (data9 === "QUESTION")) || (data9 === "NATIVE_DECISION")) || (data9 === "CANDIDATE")) || (data9 === "REVIEW")) || (data9 === "BUDGET"))){
const err28 = {instancePath:instancePath+"/coverage/" + i0,schemaPath:"#/properties/coverage/items/enum",keyword:"enum",params:{allowedValues: schema36.properties.coverage.items.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
let i1 = data8.length;
let j0;
if(i1 > 1){
const indices0 = {};
for(;i1--;){
let item0 = data8[i1];
if(typeof item0 !== "string"){
continue;
}
if(typeof indices0[item0] == "number"){
j0 = indices0[item0];
const err29 = {instancePath:instancePath+"/coverage",schemaPath:"#/properties/coverage/uniqueItems",keyword:"uniqueItems",params:{i: i1, j: j0},message:"must NOT have duplicate items (items ## "+j0+" and "+i1+" are identical)"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
break;
}
indices0[item0] = i1;
}
}
}
else {
const err30 = {instancePath:instancePath+"/coverage",schemaPath:"#/properties/coverage/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.items !== undefined){
let data10 = data.items;
if(Array.isArray(data10)){
if(data10.length > 100){
const err31 = {instancePath:instancePath+"/items",schemaPath:"#/properties/items/maxItems",keyword:"maxItems",params:{limit: 100},message:"must NOT have more than 100 items"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
const len1 = data10.length;
for(let i2=0; i2<len1; i2++){
if(!(validate24(data10[i2], {instancePath:instancePath+"/items/" + i2,parentData:data10,parentDataProperty:i2,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate24.errors : vErrors.concat(validate24.errors);
errors = vErrors.length;
}
}
}
else {
const err32 = {instancePath:instancePath+"/items",schemaPath:"#/properties/items/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
if(data.complete !== undefined){
if(typeof data.complete !== "boolean"){
const err33 = {instancePath:instancePath+"/complete",schemaPath:"#/properties/complete/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
if(data.nextCursor !== undefined){
let data13 = data.nextCursor;
const _errs32 = errors;
let valid12 = false;
const _errs33 = errors;
if(typeof data13 === "string"){
if(func1(data13) > 4096){
const err34 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
if(func1(data13) < 1){
const err35 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
}
else {
const err36 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
var _valid1 = _errs33 === errors;
valid12 = valid12 || _valid1;
const _errs35 = errors;
if(data13 !== null){
const err37 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
var _valid1 = _errs35 === errors;
valid12 = valid12 || _valid1;
if(!valid12){
const err38 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
else {
errors = _errs32;
if(vErrors !== null){
if(_errs32){
vErrors.length = _errs32;
}
else {
vErrors = null;
}
}
}
}
if(data.expiresAt !== undefined){
let data14 = data.expiresAt;
if(typeof data14 === "string"){
if(!(formats8.validate(data14))){
const err39 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
}
else {
const err40 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
}
}
else {
const err41 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
validate23.errors = vErrors;
return errors === 0;
}
validate23.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema95 = {"type":"object","properties":{"schemaVersion":{"const":1},"hostId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"afterSeq":{"$ref":"#/$defs/Seq"},"events":{"type":"array","items":{"$ref":"#/$defs/WorkflowEvent"},"maxItems":100},"nextCursor":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"complete":{"type":"boolean"},"expiresAt":{"type":"string","format":"date-time"}},"required":["schemaVersion","hostId","workflowId","afterSeq","events","nextCursor","complete","expiresAt"],"additionalProperties":true,"allOf":[{"if":{"properties":{"complete":{"const":true}},"required":["complete"]},"then":{"properties":{"nextCursor":{"type":"null"}}},"else":{"properties":{"nextCursor":{"type":"string","minLength":1,"maxLength":4096}}}}],"description":"Maximum serialized UTF-8 response page size 262144 bytes and 100 items; reject an oversized entity."};
const schema97 = {"type":"object","properties":{"schemaVersion":{"const":1},"eventId":{"type":"string","format":"uuid"},"hostId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"workflowSeq":{"$ref":"#/$defs/Seq"},"causationId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]},"occurredAt":{"type":"string","format":"date-time"},"type":{"const":"ENTITY_UPSERTED"},"entity":{"$ref":"#/$defs/SnapshotEntity"}},"required":["schemaVersion","eventId","hostId","workflowId","workflowSeq","causationId","occurredAt","type","entity"],"additionalProperties":true,"description":"Complete entity replacement within this workflow; unknown version/type must not be silently applied."};

function validate64(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate64.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.eventId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "eventId"},message:"must have required property '"+"eventId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.hostId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostId"},message:"must have required property '"+"hostId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.workflowId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.workflowSeq === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowSeq"},message:"must have required property '"+"workflowSeq"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.causationId === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "causationId"},message:"must have required property '"+"causationId"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.occurredAt === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "occurredAt"},message:"must have required property '"+"occurredAt"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.type === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.entity === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entity"},message:"must have required property '"+"entity"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err9 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.eventId !== undefined){
let data1 = data.eventId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err10 = {instancePath:instancePath+"/eventId",schemaPath:"#/properties/eventId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
else {
const err11 = {instancePath:instancePath+"/eventId",schemaPath:"#/properties/eventId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.hostId !== undefined){
let data2 = data.hostId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err12 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
else {
const err13 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.workflowId !== undefined){
let data3 = data.workflowId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err14 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
else {
const err15 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
if(data.workflowSeq !== undefined){
let data4 = data.workflowSeq;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err16 = {instancePath:instancePath+"/workflowSeq",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
else {
const err17 = {instancePath:instancePath+"/workflowSeq",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
if(data.causationId !== undefined){
let data5 = data.causationId;
const _errs13 = errors;
let valid2 = false;
const _errs14 = errors;
if(typeof data5 === "string"){
if(!(formats0.test(data5))){
const err18 = {instancePath:instancePath+"/causationId",schemaPath:"#/properties/causationId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
else {
const err19 = {instancePath:instancePath+"/causationId",schemaPath:"#/properties/causationId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
var _valid0 = _errs14 === errors;
valid2 = valid2 || _valid0;
const _errs16 = errors;
if(data5 !== null){
const err20 = {instancePath:instancePath+"/causationId",schemaPath:"#/properties/causationId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
var _valid0 = _errs16 === errors;
valid2 = valid2 || _valid0;
if(!valid2){
const err21 = {instancePath:instancePath+"/causationId",schemaPath:"#/properties/causationId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
else {
errors = _errs13;
if(vErrors !== null){
if(_errs13){
vErrors.length = _errs13;
}
else {
vErrors = null;
}
}
}
}
if(data.occurredAt !== undefined){
let data6 = data.occurredAt;
if(typeof data6 === "string"){
if(!(formats8.validate(data6))){
const err22 = {instancePath:instancePath+"/occurredAt",schemaPath:"#/properties/occurredAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
else {
const err23 = {instancePath:instancePath+"/occurredAt",schemaPath:"#/properties/occurredAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
if(data.type !== undefined){
if("ENTITY_UPSERTED" !== data.type){
const err24 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "ENTITY_UPSERTED"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
if(data.entity !== undefined){
if(!(validate24(data.entity, {instancePath:instancePath+"/entity",parentData:data,parentDataProperty:"entity",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate24.errors : vErrors.concat(validate24.errors);
errors = vErrors.length;
}
}
}
else {
const err25 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
validate64.errors = vErrors;
return errors === 0;
}
validate64.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate63(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate63.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs2 = errors;
let valid1 = true;
const _errs3 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
let missing0;
if((data.complete === undefined) && (missing0 = "complete")){
const err0 = {};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
if(data.complete !== undefined){
if(true !== data.complete){
const err1 = {};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
}
}
}
var _valid0 = _errs3 === errors;
errors = _errs2;
if(vErrors !== null){
if(_errs2){
vErrors.length = _errs2;
}
else {
vErrors = null;
}
}
let ifClause0;
if(_valid0){
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.nextCursor !== undefined){
if(data.nextCursor !== null){
const err2 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/then/properties/nextCursor/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
}
}
var _valid0 = _errs5 === errors;
valid1 = _valid0;
if(valid1){
var props0 = {};
props0.nextCursor = true;
props0.complete = true;
}
ifClause0 = "then";
}
else {
const _errs8 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.nextCursor !== undefined){
let data2 = data.nextCursor;
if(typeof data2 === "string"){
if(func1(data2) > 4096){
const err3 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/else/properties/nextCursor/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(func1(data2) < 1){
const err4 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/else/properties/nextCursor/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
else {
const err5 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/allOf/0/else/properties/nextCursor/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
}
var _valid0 = _errs8 === errors;
valid1 = _valid0;
if(valid1){
if(props0 !== true){
props0 = props0 || {};
props0.nextCursor = true;
}
}
ifClause0 = "else";
}
if(!valid1){
const err6 = {instancePath,schemaPath:"#/allOf/0/if",keyword:"if",params:{failingKeyword: ifClause0},message:"must match \""+ifClause0+"\" schema"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.hostId === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "hostId"},message:"must have required property '"+"hostId"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.workflowId === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.afterSeq === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "afterSeq"},message:"must have required property '"+"afterSeq"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.events === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "events"},message:"must have required property '"+"events"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.nextCursor === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "nextCursor"},message:"must have required property '"+"nextCursor"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.complete === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "complete"},message:"must have required property '"+"complete"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.expiresAt === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expiresAt"},message:"must have required property '"+"expiresAt"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err15 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
if(data.hostId !== undefined){
let data4 = data.hostId;
if(typeof data4 === "string"){
if(!(formats0.test(data4))){
const err16 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
else {
const err17 = {instancePath:instancePath+"/hostId",schemaPath:"#/properties/hostId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
if(data.workflowId !== undefined){
let data5 = data.workflowId;
if(typeof data5 === "string"){
if(!(formats0.test(data5))){
const err18 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
else {
const err19 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
if(data.afterSeq !== undefined){
let data6 = data.afterSeq;
if(typeof data6 === "string"){
if(!pattern5.test(data6)){
const err20 = {instancePath:instancePath+"/afterSeq",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
else {
const err21 = {instancePath:instancePath+"/afterSeq",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
if(data.events !== undefined){
let data7 = data.events;
if(Array.isArray(data7)){
if(data7.length > 100){
const err22 = {instancePath:instancePath+"/events",schemaPath:"#/properties/events/maxItems",keyword:"maxItems",params:{limit: 100},message:"must NOT have more than 100 items"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
const len0 = data7.length;
for(let i0=0; i0<len0; i0++){
if(!(validate64(data7[i0], {instancePath:instancePath+"/events/" + i0,parentData:data7,parentDataProperty:i0,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate64.errors : vErrors.concat(validate64.errors);
errors = vErrors.length;
}
}
}
else {
const err23 = {instancePath:instancePath+"/events",schemaPath:"#/properties/events/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
if(data.nextCursor !== undefined){
let data9 = data.nextCursor;
const _errs24 = errors;
let valid9 = false;
const _errs25 = errors;
if(typeof data9 === "string"){
if(func1(data9) > 4096){
const err24 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(func1(data9) < 1){
const err25 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
else {
const err26 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
var _valid1 = _errs25 === errors;
valid9 = valid9 || _valid1;
const _errs27 = errors;
if(data9 !== null){
const err27 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
var _valid1 = _errs27 === errors;
valid9 = valid9 || _valid1;
if(!valid9){
const err28 = {instancePath:instancePath+"/nextCursor",schemaPath:"#/properties/nextCursor/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
else {
errors = _errs24;
if(vErrors !== null){
if(_errs24){
vErrors.length = _errs24;
}
else {
vErrors = null;
}
}
}
}
if(data.complete !== undefined){
if(typeof data.complete !== "boolean"){
const err29 = {instancePath:instancePath+"/complete",schemaPath:"#/properties/complete/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
if(data.expiresAt !== undefined){
let data11 = data.expiresAt;
if(typeof data11 === "string"){
if(!(formats8.validate(data11))){
const err30 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
else {
const err31 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
}
else {
const err32 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
validate63.errors = vErrors;
return errors === 0;
}
validate63.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema99 = {"type":"object","properties":{"schemaVersion":{"const":1},"code":{"type":"string","enum":["INVALID_REQUEST","ATTACHMENT_LIMIT_EXCEEDED","DIRECTORY_NOT_FOUND","DIRECTORY_NOT_A_DIRECTORY","EXECUTION_CONFIG_REQUIRED","EXECUTION_MODEL_UNAVAILABLE","EXECUTION_MODE_NOT_DECLARED","EXECUTION_ADMISSION_BLOCKED","DIRECTORY_OUTSIDE_ROOT","DIRECTORY_UNREADABLE","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND","IDEMPOTENCY_CONFLICT","STATE_CONFLICT","ATTACHMENT_NOT_READY","STALE_RUNTIME_EPOCH","CURSOR_EXPIRED","ARTIFACT_EXPIRED","INSPECTION_EXPIRED","GONE","PAYLOAD_TOO_LARGE","MEDIA_TYPE_UNSUPPORTED","RATE_LIMITED","RUNTIME_UNAVAILABLE"]},"reasonCode":{"anyOf":[{"type":"string","enum":["INVALID_REQUEST","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND","COMMAND_KEY_CONFLICT","VERSION_CONFLICT","STALE_BINDING","STALE_CONTRACT","STATE_CONFLICT","DELIVERY_UNKNOWN","STOP_UNCONFIRMED","CAPABILITY_UNVERIFIED","QUEUE_FULL","CURSOR_EXPIRED","CANDIDATE_EXPIRED","PAGE_ENTITY_TOO_LARGE","STORAGE_UNAVAILABLE"]},{"type":"string","minLength":1,"maxLength":4096,"not":{"enum":["INVALID_REQUEST","UNAUTHENTICATED","FORBIDDEN","NOT_FOUND","COMMAND_KEY_CONFLICT","VERSION_CONFLICT","STALE_BINDING","STALE_CONTRACT","STATE_CONFLICT","DELIVERY_UNKNOWN","STOP_UNCONFIRMED","CAPABILITY_UNVERIFIED","QUEUE_FULL","CURSOR_EXPIRED","CANDIDATE_EXPIRED","PAGE_ENTITY_TOO_LARGE","STORAGE_UNAVAILABLE"]}}],"description":"Stable extensible registry: see REASON-CODES.md. Unknown values must be displayed safely without automatic action or inferred command outcome."},"message":{"type":"string","minLength":1,"maxLength":4096},"currentEntityRevision":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"currentFacts":{"anyOf":[{"$ref":"#/$defs/CurrentFacts"},{"type":"null"}]},"allowedActions":{"type":"array","items":{"$ref":"#/$defs/AllowedAction"}},"receiptUrl":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"retryable":{"type":"boolean"},"requestId":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"runId":{"anyOf":[{"type":"string","format":"uuid"},{"type":"null"}]}},"required":["schemaVersion","code","reasonCode","message","currentEntityRevision","currentFacts","allowedActions","receiptUrl","retryable","requestId"],"additionalProperties":true,"description":"A typed error is diagnostic and is not by itself proof that a command was not committed. Non-2xx, transport errors and unreadable or empty 2xx leave command acceptance unknown; query/replay the original key. retryable is not commit evidence."};
const schema101 = {"type":"object","properties":{"entityKind":{"type":"string","minLength":1,"maxLength":4096},"entityId":{"type":"string","format":"uuid"},"state":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]},"entityRevision":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"bindingGeneration":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]}},"required":["entityKind","entityId","state","entityRevision","bindingGeneration"],"additionalProperties":true};

function validate71(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate71.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.entityKind === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityKind"},message:"must have required property '"+"entityKind"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.entityId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityId"},message:"must have required property '"+"entityId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.state === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "state"},message:"must have required property '"+"state"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.entityRevision === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entityRevision"},message:"must have required property '"+"entityRevision"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.bindingGeneration === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingGeneration"},message:"must have required property '"+"bindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.entityKind !== undefined){
let data0 = data.entityKind;
if(typeof data0 === "string"){
if(func1(data0) > 4096){
const err5 = {instancePath:instancePath+"/entityKind",schemaPath:"#/properties/entityKind/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(func1(data0) < 1){
const err6 = {instancePath:instancePath+"/entityKind",schemaPath:"#/properties/entityKind/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
else {
const err7 = {instancePath:instancePath+"/entityKind",schemaPath:"#/properties/entityKind/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.entityId !== undefined){
let data1 = data.entityId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err8 = {instancePath:instancePath+"/entityId",schemaPath:"#/properties/entityId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
else {
const err9 = {instancePath:instancePath+"/entityId",schemaPath:"#/properties/entityId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.state !== undefined){
let data2 = data.state;
const _errs7 = errors;
let valid1 = false;
const _errs8 = errors;
if(typeof data2 === "string"){
if(func1(data2) > 4096){
const err10 = {instancePath:instancePath+"/state",schemaPath:"#/properties/state/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(func1(data2) < 1){
const err11 = {instancePath:instancePath+"/state",schemaPath:"#/properties/state/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
else {
const err12 = {instancePath:instancePath+"/state",schemaPath:"#/properties/state/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
var _valid0 = _errs8 === errors;
valid1 = valid1 || _valid0;
const _errs10 = errors;
if(data2 !== null){
const err13 = {instancePath:instancePath+"/state",schemaPath:"#/properties/state/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
var _valid0 = _errs10 === errors;
valid1 = valid1 || _valid0;
if(!valid1){
const err14 = {instancePath:instancePath+"/state",schemaPath:"#/properties/state/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
else {
errors = _errs7;
if(vErrors !== null){
if(_errs7){
vErrors.length = _errs7;
}
else {
vErrors = null;
}
}
}
}
if(data.entityRevision !== undefined){
let data3 = data.entityRevision;
const _errs13 = errors;
let valid2 = false;
const _errs14 = errors;
if(typeof data3 === "string"){
if(!pattern5.test(data3)){
const err15 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
var _valid1 = _errs14 === errors;
valid2 = valid2 || _valid1;
const _errs17 = errors;
if(data3 !== null){
const err17 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/properties/entityRevision/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
var _valid1 = _errs17 === errors;
valid2 = valid2 || _valid1;
if(!valid2){
const err18 = {instancePath:instancePath+"/entityRevision",schemaPath:"#/properties/entityRevision/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
else {
errors = _errs13;
if(vErrors !== null){
if(_errs13){
vErrors.length = _errs13;
}
else {
vErrors = null;
}
}
}
}
if(data.bindingGeneration !== undefined){
let data4 = data.bindingGeneration;
const _errs20 = errors;
let valid4 = false;
const _errs21 = errors;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err19 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
var _valid2 = _errs21 === errors;
valid4 = valid4 || _valid2;
const _errs24 = errors;
if(data4 !== null){
const err21 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/properties/bindingGeneration/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
var _valid2 = _errs24 === errors;
valid4 = valid4 || _valid2;
if(!valid4){
const err22 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/properties/bindingGeneration/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
else {
errors = _errs20;
if(vErrors !== null){
if(_errs20){
vErrors.length = _errs20;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err23 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
validate71.errors = vErrors;
return errors === 0;
}
validate71.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate70(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate70.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.code === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "code"},message:"must have required property '"+"code"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.reasonCode === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reasonCode"},message:"must have required property '"+"reasonCode"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.message === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "message"},message:"must have required property '"+"message"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.currentEntityRevision === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "currentEntityRevision"},message:"must have required property '"+"currentEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.currentFacts === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "currentFacts"},message:"must have required property '"+"currentFacts"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.allowedActions === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "allowedActions"},message:"must have required property '"+"allowedActions"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.receiptUrl === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "receiptUrl"},message:"must have required property '"+"receiptUrl"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.retryable === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "retryable"},message:"must have required property '"+"retryable"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.requestId === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "requestId"},message:"must have required property '"+"requestId"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err10 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.code !== undefined){
let data1 = data.code;
if(typeof data1 !== "string"){
const err11 = {instancePath:instancePath+"/code",schemaPath:"#/properties/code/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(!(((((((((((((((((((((((((data1 === "INVALID_REQUEST") || (data1 === "ATTACHMENT_LIMIT_EXCEEDED")) || (data1 === "DIRECTORY_NOT_FOUND")) || (data1 === "DIRECTORY_NOT_A_DIRECTORY")) || (data1 === "EXECUTION_CONFIG_REQUIRED")) || (data1 === "EXECUTION_MODEL_UNAVAILABLE")) || (data1 === "EXECUTION_MODE_NOT_DECLARED")) || (data1 === "EXECUTION_ADMISSION_BLOCKED")) || (data1 === "DIRECTORY_OUTSIDE_ROOT")) || (data1 === "DIRECTORY_UNREADABLE")) || (data1 === "UNAUTHENTICATED")) || (data1 === "FORBIDDEN")) || (data1 === "NOT_FOUND")) || (data1 === "IDEMPOTENCY_CONFLICT")) || (data1 === "STATE_CONFLICT")) || (data1 === "ATTACHMENT_NOT_READY")) || (data1 === "STALE_RUNTIME_EPOCH")) || (data1 === "CURSOR_EXPIRED")) || (data1 === "ARTIFACT_EXPIRED")) || (data1 === "INSPECTION_EXPIRED")) || (data1 === "GONE")) || (data1 === "PAYLOAD_TOO_LARGE")) || (data1 === "MEDIA_TYPE_UNSUPPORTED")) || (data1 === "RATE_LIMITED")) || (data1 === "RUNTIME_UNAVAILABLE"))){
const err12 = {instancePath:instancePath+"/code",schemaPath:"#/properties/code/enum",keyword:"enum",params:{allowedValues: schema99.properties.code.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.reasonCode !== undefined){
let data2 = data.reasonCode;
const _errs6 = errors;
let valid1 = false;
const _errs7 = errors;
if(typeof data2 !== "string"){
const err13 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(!(((((((((((((((((data2 === "INVALID_REQUEST") || (data2 === "UNAUTHENTICATED")) || (data2 === "FORBIDDEN")) || (data2 === "NOT_FOUND")) || (data2 === "COMMAND_KEY_CONFLICT")) || (data2 === "VERSION_CONFLICT")) || (data2 === "STALE_BINDING")) || (data2 === "STALE_CONTRACT")) || (data2 === "STATE_CONFLICT")) || (data2 === "DELIVERY_UNKNOWN")) || (data2 === "STOP_UNCONFIRMED")) || (data2 === "CAPABILITY_UNVERIFIED")) || (data2 === "QUEUE_FULL")) || (data2 === "CURSOR_EXPIRED")) || (data2 === "CANDIDATE_EXPIRED")) || (data2 === "PAGE_ENTITY_TOO_LARGE")) || (data2 === "STORAGE_UNAVAILABLE"))){
const err14 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/0/enum",keyword:"enum",params:{allowedValues: schema99.properties.reasonCode.anyOf[0].enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
var _valid0 = _errs7 === errors;
valid1 = valid1 || _valid0;
const _errs9 = errors;
const _errs11 = errors;
const _errs12 = errors;
if(!(((((((((((((((((data2 === "INVALID_REQUEST") || (data2 === "UNAUTHENTICATED")) || (data2 === "FORBIDDEN")) || (data2 === "NOT_FOUND")) || (data2 === "COMMAND_KEY_CONFLICT")) || (data2 === "VERSION_CONFLICT")) || (data2 === "STALE_BINDING")) || (data2 === "STALE_CONTRACT")) || (data2 === "STATE_CONFLICT")) || (data2 === "DELIVERY_UNKNOWN")) || (data2 === "STOP_UNCONFIRMED")) || (data2 === "CAPABILITY_UNVERIFIED")) || (data2 === "QUEUE_FULL")) || (data2 === "CURSOR_EXPIRED")) || (data2 === "CANDIDATE_EXPIRED")) || (data2 === "PAGE_ENTITY_TOO_LARGE")) || (data2 === "STORAGE_UNAVAILABLE"))){
const err15 = {};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
var valid2 = _errs12 === errors;
if(valid2){
const err16 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/1/not",keyword:"not",params:{},message:"must NOT be valid"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
else {
errors = _errs11;
if(vErrors !== null){
if(_errs11){
vErrors.length = _errs11;
}
else {
vErrors = null;
}
}
}
if(typeof data2 === "string"){
if(func1(data2) > 4096){
const err17 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/1/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(func1(data2) < 1){
const err18 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/1/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
else {
const err19 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf/1/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
var _valid0 = _errs9 === errors;
valid1 = valid1 || _valid0;
if(!valid1){
const err20 = {instancePath:instancePath+"/reasonCode",schemaPath:"#/properties/reasonCode/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
else {
errors = _errs6;
if(vErrors !== null){
if(_errs6){
vErrors.length = _errs6;
}
else {
vErrors = null;
}
}
}
}
if(data.message !== undefined){
let data3 = data.message;
if(typeof data3 === "string"){
if(func1(data3) > 4096){
const err21 = {instancePath:instancePath+"/message",schemaPath:"#/properties/message/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(func1(data3) < 1){
const err22 = {instancePath:instancePath+"/message",schemaPath:"#/properties/message/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
else {
const err23 = {instancePath:instancePath+"/message",schemaPath:"#/properties/message/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
if(data.currentEntityRevision !== undefined){
let data4 = data.currentEntityRevision;
const _errs16 = errors;
let valid3 = false;
const _errs17 = errors;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err24 = {instancePath:instancePath+"/currentEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
else {
const err25 = {instancePath:instancePath+"/currentEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
var _valid1 = _errs17 === errors;
valid3 = valid3 || _valid1;
const _errs20 = errors;
if(data4 !== null){
const err26 = {instancePath:instancePath+"/currentEntityRevision",schemaPath:"#/properties/currentEntityRevision/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
var _valid1 = _errs20 === errors;
valid3 = valid3 || _valid1;
if(!valid3){
const err27 = {instancePath:instancePath+"/currentEntityRevision",schemaPath:"#/properties/currentEntityRevision/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
else {
errors = _errs16;
if(vErrors !== null){
if(_errs16){
vErrors.length = _errs16;
}
else {
vErrors = null;
}
}
}
}
if(data.currentFacts !== undefined){
let data5 = data.currentFacts;
const _errs23 = errors;
let valid5 = false;
const _errs24 = errors;
if(!(validate71(data5, {instancePath:instancePath+"/currentFacts",parentData:data,parentDataProperty:"currentFacts",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate71.errors : vErrors.concat(validate71.errors);
errors = vErrors.length;
}
var _valid2 = _errs24 === errors;
valid5 = valid5 || _valid2;
const _errs25 = errors;
if(data5 !== null){
const err28 = {instancePath:instancePath+"/currentFacts",schemaPath:"#/properties/currentFacts/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
var _valid2 = _errs25 === errors;
valid5 = valid5 || _valid2;
if(!valid5){
const err29 = {instancePath:instancePath+"/currentFacts",schemaPath:"#/properties/currentFacts/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
else {
errors = _errs23;
if(vErrors !== null){
if(_errs23){
vErrors.length = _errs23;
}
else {
vErrors = null;
}
}
}
}
if(data.allowedActions !== undefined){
let data6 = data.allowedActions;
if(Array.isArray(data6)){
const len0 = data6.length;
for(let i0=0; i0<len0; i0++){
if(!(validate26(data6[i0], {instancePath:instancePath+"/allowedActions/" + i0,parentData:data6,parentDataProperty:i0,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate26.errors : vErrors.concat(validate26.errors);
errors = vErrors.length;
}
}
}
else {
const err30 = {instancePath:instancePath+"/allowedActions",schemaPath:"#/properties/allowedActions/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.receiptUrl !== undefined){
let data8 = data.receiptUrl;
const _errs31 = errors;
let valid8 = false;
const _errs32 = errors;
if(typeof data8 === "string"){
if(func1(data8) > 4096){
const err31 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
if(func1(data8) < 1){
const err32 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
var _valid3 = _errs32 === errors;
valid8 = valid8 || _valid3;
const _errs34 = errors;
if(data8 !== null){
const err34 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
var _valid3 = _errs34 === errors;
valid8 = valid8 || _valid3;
if(!valid8){
const err35 = {instancePath:instancePath+"/receiptUrl",schemaPath:"#/properties/receiptUrl/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
else {
errors = _errs31;
if(vErrors !== null){
if(_errs31){
vErrors.length = _errs31;
}
else {
vErrors = null;
}
}
}
}
if(data.retryable !== undefined){
if(typeof data.retryable !== "boolean"){
const err36 = {instancePath:instancePath+"/retryable",schemaPath:"#/properties/retryable/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
if(data.requestId !== undefined){
let data10 = data.requestId;
const _errs39 = errors;
let valid9 = false;
const _errs40 = errors;
if(typeof data10 === "string"){
if(func1(data10) > 4096){
const err37 = {instancePath:instancePath+"/requestId",schemaPath:"#/properties/requestId/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
if(func1(data10) < 1){
const err38 = {instancePath:instancePath+"/requestId",schemaPath:"#/properties/requestId/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
else {
const err39 = {instancePath:instancePath+"/requestId",schemaPath:"#/properties/requestId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
var _valid4 = _errs40 === errors;
valid9 = valid9 || _valid4;
const _errs42 = errors;
if(data10 !== null){
const err40 = {instancePath:instancePath+"/requestId",schemaPath:"#/properties/requestId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
var _valid4 = _errs42 === errors;
valid9 = valid9 || _valid4;
if(!valid9){
const err41 = {instancePath:instancePath+"/requestId",schemaPath:"#/properties/requestId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
else {
errors = _errs39;
if(vErrors !== null){
if(_errs39){
vErrors.length = _errs39;
}
else {
vErrors = null;
}
}
}
}
if(data.runId !== undefined){
let data11 = data.runId;
const _errs45 = errors;
let valid10 = false;
const _errs46 = errors;
if(typeof data11 === "string"){
if(!(formats0.test(data11))){
const err42 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf/0/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
else {
const err43 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
var _valid5 = _errs46 === errors;
valid10 = valid10 || _valid5;
const _errs48 = errors;
if(data11 !== null){
const err44 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
var _valid5 = _errs48 === errors;
valid10 = valid10 || _valid5;
if(!valid10){
const err45 = {instancePath:instancePath+"/runId",schemaPath:"#/properties/runId/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
else {
errors = _errs45;
if(vErrors !== null){
if(_errs45){
vErrors.length = _errs45;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err46 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
validate70.errors = vErrors;
return errors === 0;
}
validate70.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema104 = {"oneOf":[{"$ref":"#/$defs/CreateWorkflowCommand"},{"$ref":"#/$defs/PostMessageCommand"},{"$ref":"#/$defs/AnswerQuestionCommand"},{"$ref":"#/$defs/PauseDispatchCommand"},{"$ref":"#/$defs/ResumeDispatchCommand"},{"$ref":"#/$defs/CancelWorkflowCommand"},{"$ref":"#/$defs/AcceptTaskCommand"},{"$ref":"#/$defs/ReportResultCommand"},{"$ref":"#/$defs/ReportReviewCommand"},{"$ref":"#/$defs/PrepareAndActivateWorkflowCommand"},{"$ref":"#/$defs/AssignQaCommand"},{"$ref":"#/$defs/RequestReworkCommand"},{"$ref":"#/$defs/TakeOverCommand"},{"$ref":"#/$defs/ReturnControlCommand"}]};
const schema105 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"CREATE_WORKFLOW"},"payload":{"$ref":"#/$defs/CreateWorkflowPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema107 = {"type":"object","properties":{"projectId":{"type":"string","format":"uuid"},"title":{"type":"string","minLength":1,"maxLength":4096},"authorization":{"$ref":"#/$defs/InitialAuthorization"}},"required":["projectId","title","authorization"],"additionalProperties":false};
const schema108 = {"type":"object","properties":{"goalLineageId":{"type":"string","format":"uuid"},"authorizationGrantId":{"type":"string","format":"uuid"},"budgetScopeId":{"type":"string","format":"uuid"},"approvedScope":{"type":"string","minLength":1,"maxLength":4096},"maxCalls":{"type":"integer","minimum":0},"maxAttempts":{"type":"integer","minimum":0},"maxWallSeconds":{"type":"integer","minimum":0},"maxTasks":{"type":"integer","minimum":0},"maxArtifactBytes":{"$ref":"#/$defs/Seq"},"maxContextTokens":{"anyOf":[{"$ref":"#/$defs/Seq"},{"type":"null"}]},"maxCost":{"anyOf":[{"type":"string","pattern":"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},{"type":"null"}]},"currency":{"anyOf":[{"type":"string","minLength":1,"maxLength":4096},{"type":"null"}]}},"required":["goalLineageId","authorizationGrantId","budgetScopeId","approvedScope","maxCalls","maxAttempts","maxWallSeconds","maxTasks","maxArtifactBytes","maxContextTokens","maxCost","currency"],"additionalProperties":false};
const func105 = Object.prototype.hasOwnProperty;

function validate78(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate78.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.goalLineageId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "goalLineageId"},message:"must have required property '"+"goalLineageId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.authorizationGrantId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "authorizationGrantId"},message:"must have required property '"+"authorizationGrantId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.budgetScopeId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "budgetScopeId"},message:"must have required property '"+"budgetScopeId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.approvedScope === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "approvedScope"},message:"must have required property '"+"approvedScope"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.maxCalls === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxCalls"},message:"must have required property '"+"maxCalls"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.maxAttempts === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxAttempts"},message:"must have required property '"+"maxAttempts"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.maxWallSeconds === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxWallSeconds"},message:"must have required property '"+"maxWallSeconds"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.maxTasks === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxTasks"},message:"must have required property '"+"maxTasks"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.maxArtifactBytes === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxArtifactBytes"},message:"must have required property '"+"maxArtifactBytes"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.maxContextTokens === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxContextTokens"},message:"must have required property '"+"maxContextTokens"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.maxCost === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "maxCost"},message:"must have required property '"+"maxCost"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.currency === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "currency"},message:"must have required property '"+"currency"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
for(const key0 in data){
if(!(func105.call(schema108.properties, key0))){
const err12 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.goalLineageId !== undefined){
let data0 = data.goalLineageId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err13 = {instancePath:instancePath+"/goalLineageId",schemaPath:"#/properties/goalLineageId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/goalLineageId",schemaPath:"#/properties/goalLineageId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.authorizationGrantId !== undefined){
let data1 = data.authorizationGrantId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err15 = {instancePath:instancePath+"/authorizationGrantId",schemaPath:"#/properties/authorizationGrantId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/authorizationGrantId",schemaPath:"#/properties/authorizationGrantId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.budgetScopeId !== undefined){
let data2 = data.budgetScopeId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err17 = {instancePath:instancePath+"/budgetScopeId",schemaPath:"#/properties/budgetScopeId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/budgetScopeId",schemaPath:"#/properties/budgetScopeId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.approvedScope !== undefined){
let data3 = data.approvedScope;
if(typeof data3 === "string"){
if(func1(data3) > 4096){
const err19 = {instancePath:instancePath+"/approvedScope",schemaPath:"#/properties/approvedScope/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
if(func1(data3) < 1){
const err20 = {instancePath:instancePath+"/approvedScope",schemaPath:"#/properties/approvedScope/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
else {
const err21 = {instancePath:instancePath+"/approvedScope",schemaPath:"#/properties/approvedScope/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
if(data.maxCalls !== undefined){
let data4 = data.maxCalls;
if(!(((typeof data4 == "number") && (!(data4 % 1) && !isNaN(data4))) && (isFinite(data4)))){
const err22 = {instancePath:instancePath+"/maxCalls",schemaPath:"#/properties/maxCalls/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
if((typeof data4 == "number") && (isFinite(data4))){
if(data4 < 0 || isNaN(data4)){
const err23 = {instancePath:instancePath+"/maxCalls",schemaPath:"#/properties/maxCalls/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
}
if(data.maxAttempts !== undefined){
let data5 = data.maxAttempts;
if(!(((typeof data5 == "number") && (!(data5 % 1) && !isNaN(data5))) && (isFinite(data5)))){
const err24 = {instancePath:instancePath+"/maxAttempts",schemaPath:"#/properties/maxAttempts/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if((typeof data5 == "number") && (isFinite(data5))){
if(data5 < 0 || isNaN(data5)){
const err25 = {instancePath:instancePath+"/maxAttempts",schemaPath:"#/properties/maxAttempts/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
}
if(data.maxWallSeconds !== undefined){
let data6 = data.maxWallSeconds;
if(!(((typeof data6 == "number") && (!(data6 % 1) && !isNaN(data6))) && (isFinite(data6)))){
const err26 = {instancePath:instancePath+"/maxWallSeconds",schemaPath:"#/properties/maxWallSeconds/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
if((typeof data6 == "number") && (isFinite(data6))){
if(data6 < 0 || isNaN(data6)){
const err27 = {instancePath:instancePath+"/maxWallSeconds",schemaPath:"#/properties/maxWallSeconds/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
}
if(data.maxTasks !== undefined){
let data7 = data.maxTasks;
if(!(((typeof data7 == "number") && (!(data7 % 1) && !isNaN(data7))) && (isFinite(data7)))){
const err28 = {instancePath:instancePath+"/maxTasks",schemaPath:"#/properties/maxTasks/type",keyword:"type",params:{type: "integer"},message:"must be integer"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
if((typeof data7 == "number") && (isFinite(data7))){
if(data7 < 0 || isNaN(data7)){
const err29 = {instancePath:instancePath+"/maxTasks",schemaPath:"#/properties/maxTasks/minimum",keyword:"minimum",params:{comparison: ">=", limit: 0},message:"must be >= 0"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
}
if(data.maxArtifactBytes !== undefined){
let data8 = data.maxArtifactBytes;
if(typeof data8 === "string"){
if(!pattern5.test(data8)){
const err30 = {instancePath:instancePath+"/maxArtifactBytes",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
else {
const err31 = {instancePath:instancePath+"/maxArtifactBytes",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
if(data.maxContextTokens !== undefined){
let data9 = data.maxContextTokens;
const _errs22 = errors;
let valid2 = false;
const _errs23 = errors;
if(typeof data9 === "string"){
if(!pattern5.test(data9)){
const err32 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
var _valid0 = _errs23 === errors;
valid2 = valid2 || _valid0;
const _errs26 = errors;
if(data9 !== null){
const err34 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/properties/maxContextTokens/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
var _valid0 = _errs26 === errors;
valid2 = valid2 || _valid0;
if(!valid2){
const err35 = {instancePath:instancePath+"/maxContextTokens",schemaPath:"#/properties/maxContextTokens/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
else {
errors = _errs22;
if(vErrors !== null){
if(_errs22){
vErrors.length = _errs22;
}
else {
vErrors = null;
}
}
}
}
if(data.maxCost !== undefined){
let data10 = data.maxCost;
const _errs29 = errors;
let valid4 = false;
const _errs30 = errors;
if(typeof data10 === "string"){
if(!pattern39.test(data10)){
const err36 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf/0/pattern",keyword:"pattern",params:{pattern: "^(0|[1-9][0-9]*)(\\.[0-9]+)?$"},message:"must match pattern \""+"^(0|[1-9][0-9]*)(\\.[0-9]+)?$"+"\""};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
else {
const err37 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
var _valid1 = _errs30 === errors;
valid4 = valid4 || _valid1;
const _errs32 = errors;
if(data10 !== null){
const err38 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
var _valid1 = _errs32 === errors;
valid4 = valid4 || _valid1;
if(!valid4){
const err39 = {instancePath:instancePath+"/maxCost",schemaPath:"#/properties/maxCost/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
else {
errors = _errs29;
if(vErrors !== null){
if(_errs29){
vErrors.length = _errs29;
}
else {
vErrors = null;
}
}
}
}
if(data.currency !== undefined){
let data11 = data.currency;
const _errs35 = errors;
let valid5 = false;
const _errs36 = errors;
if(typeof data11 === "string"){
if(func1(data11) > 4096){
const err40 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/0/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
if(func1(data11) < 1){
const err41 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/0/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
}
else {
const err42 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
var _valid2 = _errs36 === errors;
valid5 = valid5 || _valid2;
const _errs38 = errors;
if(data11 !== null){
const err43 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
var _valid2 = _errs38 === errors;
valid5 = valid5 || _valid2;
if(!valid5){
const err44 = {instancePath:instancePath+"/currency",schemaPath:"#/properties/currency/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
else {
errors = _errs35;
if(vErrors !== null){
if(_errs35){
vErrors.length = _errs35;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err45 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
validate78.errors = vErrors;
return errors === 0;
}
validate78.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate77(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate77.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.projectId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "projectId"},message:"must have required property '"+"projectId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.title === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "title"},message:"must have required property '"+"title"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.authorization === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "authorization"},message:"must have required property '"+"authorization"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
for(const key0 in data){
if(!(((key0 === "projectId") || (key0 === "title")) || (key0 === "authorization"))){
const err3 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
if(data.projectId !== undefined){
let data0 = data.projectId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err4 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
else {
const err5 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.title !== undefined){
let data1 = data.title;
if(typeof data1 === "string"){
if(func1(data1) > 4096){
const err6 = {instancePath:instancePath+"/title",schemaPath:"#/properties/title/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(func1(data1) < 1){
const err7 = {instancePath:instancePath+"/title",schemaPath:"#/properties/title/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/title",schemaPath:"#/properties/title/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.authorization !== undefined){
if(!(validate78(data.authorization, {instancePath:instancePath+"/authorization",parentData:data,parentDataProperty:"authorization",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate78.errors : vErrors.concat(validate78.errors);
errors = vErrors.length;
}
}
}
else {
const err9 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
validate77.errors = vErrors;
return errors === 0;
}
validate77.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate76(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate76.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("CREATE_WORKFLOW" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "CREATE_WORKFLOW"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate77(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate77.errors : vErrors.concat(validate77.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate76.errors = vErrors;
return errors === 0;
}
validate76.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema111 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"POST_MESSAGE"},"payload":{"$ref":"#/$defs/PostMessagePayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema113 = {"type":"object","properties":{"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"text":{"type":"string","minLength":1,"maxLength":4096},"expectedContractRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"requestedMode":{"type":"string","enum":["NEXT_SAFE_BOUNDARY","STEER_PREFERRED","STEER_REQUIRED"],"description":"Requested delivery path policy: NEXT_SAFE_BOUNDARY, STEER_PREFERRED, or STEER_REQUIRED. This is not the acceptanceMode; actualPath and native/business evidence are separately observed."}},"required":["taskId","attemptId","text","expectedContractRevision","expectedBindingGeneration","requestedMode"],"additionalProperties":false};

function validate83(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate83.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.taskId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "taskId"},message:"must have required property '"+"taskId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.attemptId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "attemptId"},message:"must have required property '"+"attemptId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.text === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "text"},message:"must have required property '"+"text"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.expectedContractRevision === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedContractRevision"},message:"must have required property '"+"expectedContractRevision"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.expectedBindingGeneration === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedBindingGeneration"},message:"must have required property '"+"expectedBindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.requestedMode === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "requestedMode"},message:"must have required property '"+"requestedMode"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
for(const key0 in data){
if(!((((((key0 === "taskId") || (key0 === "attemptId")) || (key0 === "text")) || (key0 === "expectedContractRevision")) || (key0 === "expectedBindingGeneration")) || (key0 === "requestedMode"))){
const err6 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.taskId !== undefined){
let data0 = data.taskId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err7 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.attemptId !== undefined){
let data1 = data.attemptId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err9 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.text !== undefined){
let data2 = data.text;
if(typeof data2 === "string"){
if(func1(data2) > 4096){
const err11 = {instancePath:instancePath+"/text",schemaPath:"#/properties/text/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(func1(data2) < 1){
const err12 = {instancePath:instancePath+"/text",schemaPath:"#/properties/text/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
else {
const err13 = {instancePath:instancePath+"/text",schemaPath:"#/properties/text/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.expectedContractRevision !== undefined){
let data3 = data.expectedContractRevision;
if(typeof data3 === "string"){
if(!pattern5.test(data3)){
const err14 = {instancePath:instancePath+"/expectedContractRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
else {
const err15 = {instancePath:instancePath+"/expectedContractRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
if(data.expectedBindingGeneration !== undefined){
let data4 = data.expectedBindingGeneration;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err16 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
else {
const err17 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
if(data.requestedMode !== undefined){
let data5 = data.requestedMode;
if(typeof data5 !== "string"){
const err18 = {instancePath:instancePath+"/requestedMode",schemaPath:"#/properties/requestedMode/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
if(!(((data5 === "NEXT_SAFE_BOUNDARY") || (data5 === "STEER_PREFERRED")) || (data5 === "STEER_REQUIRED"))){
const err19 = {instancePath:instancePath+"/requestedMode",schemaPath:"#/properties/requestedMode/enum",keyword:"enum",params:{allowedValues: schema113.properties.requestedMode.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
}
else {
const err20 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
validate83.errors = vErrors;
return errors === 0;
}
validate83.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate82(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate82.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("POST_MESSAGE" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "POST_MESSAGE"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate83(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate83.errors : vErrors.concat(validate83.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate82.errors = vErrors;
return errors === 0;
}
validate82.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema116 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"ANSWER_QUESTION"},"payload":{"$ref":"#/$defs/AnswerQuestionPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema118 = {"type":"object","properties":{"questionId":{"type":"string","format":"uuid"},"expectedQuestionRevision":{"$ref":"#/$defs/Seq"},"answer":{"type":"string","minLength":1,"maxLength":4096}},"required":["questionId","expectedQuestionRevision","answer"],"additionalProperties":false};

function validate87(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate87.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.questionId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "questionId"},message:"must have required property '"+"questionId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.expectedQuestionRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedQuestionRevision"},message:"must have required property '"+"expectedQuestionRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.answer === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "answer"},message:"must have required property '"+"answer"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
for(const key0 in data){
if(!(((key0 === "questionId") || (key0 === "expectedQuestionRevision")) || (key0 === "answer"))){
const err3 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
if(data.questionId !== undefined){
let data0 = data.questionId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err4 = {instancePath:instancePath+"/questionId",schemaPath:"#/properties/questionId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
else {
const err5 = {instancePath:instancePath+"/questionId",schemaPath:"#/properties/questionId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.expectedQuestionRevision !== undefined){
let data1 = data.expectedQuestionRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err6 = {instancePath:instancePath+"/expectedQuestionRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
else {
const err7 = {instancePath:instancePath+"/expectedQuestionRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.answer !== undefined){
let data2 = data.answer;
if(typeof data2 === "string"){
if(func1(data2) > 4096){
const err8 = {instancePath:instancePath+"/answer",schemaPath:"#/properties/answer/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(func1(data2) < 1){
const err9 = {instancePath:instancePath+"/answer",schemaPath:"#/properties/answer/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/answer",schemaPath:"#/properties/answer/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
}
else {
const err11 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
validate87.errors = vErrors;
return errors === 0;
}
validate87.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate86(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate86.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("ANSWER_QUESTION" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "ANSWER_QUESTION"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate87(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate87.errors : vErrors.concat(validate87.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate86.errors = vErrors;
return errors === 0;
}
validate86.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema120 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"PAUSE_DISPATCH"},"payload":{"$ref":"#/$defs/ControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema122 = {"type":"object","properties":{"reason":{"type":"string","minLength":1,"maxLength":4096}},"required":["reason"],"additionalProperties":false};

function validate90(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate90.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("PAUSE_DISPATCH" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "PAUSE_DISPATCH"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
let data4 = data.payload;
if(data4 && typeof data4 == "object" && !Array.isArray(data4)){
if(data4.reason === undefined){
const err12 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/required",keyword:"required",params:{missingProperty: "reason"},message:"must have required property '"+"reason"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
for(const key1 in data4){
if(!(key1 === "reason")){
const err13 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key1},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data4.reason !== undefined){
let data5 = data4.reason;
if(typeof data5 === "string"){
if(func1(data5) > 4096){
const err14 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(func1(data5) < 1){
const err15 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
}
else {
const err17 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
}
else {
const err18 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
validate90.errors = vErrors;
return errors === 0;
}
validate90.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema123 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"RESUME_DISPATCH"},"payload":{"$ref":"#/$defs/ControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};

function validate92(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate92.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("RESUME_DISPATCH" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "RESUME_DISPATCH"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
let data4 = data.payload;
if(data4 && typeof data4 == "object" && !Array.isArray(data4)){
if(data4.reason === undefined){
const err12 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/required",keyword:"required",params:{missingProperty: "reason"},message:"must have required property '"+"reason"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
for(const key1 in data4){
if(!(key1 === "reason")){
const err13 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key1},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data4.reason !== undefined){
let data5 = data4.reason;
if(typeof data5 === "string"){
if(func1(data5) > 4096){
const err14 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(func1(data5) < 1){
const err15 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
}
else {
const err17 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
}
else {
const err18 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
validate92.errors = vErrors;
return errors === 0;
}
validate92.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema126 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"CANCEL_WORKFLOW"},"payload":{"$ref":"#/$defs/ControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};

function validate94(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate94.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("CANCEL_WORKFLOW" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "CANCEL_WORKFLOW"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
let data4 = data.payload;
if(data4 && typeof data4 == "object" && !Array.isArray(data4)){
if(data4.reason === undefined){
const err12 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/required",keyword:"required",params:{missingProperty: "reason"},message:"must have required property '"+"reason"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
for(const key1 in data4){
if(!(key1 === "reason")){
const err13 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key1},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data4.reason !== undefined){
let data5 = data4.reason;
if(typeof data5 === "string"){
if(func1(data5) > 4096){
const err14 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(func1(data5) < 1){
const err15 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/payload/reason",schemaPath:"#/$defs/ControlPayload/properties/reason/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
}
else {
const err17 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ControlPayload/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
}
else {
const err18 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
validate94.errors = vErrors;
return errors === 0;
}
validate94.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema129 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"ACCEPT_TASK"},"payload":{"$ref":"#/$defs/AcceptTaskPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema131 = {"type":"object","properties":{"reportId":{"type":"string","format":"uuid"},"expectedTaskRevision":{"$ref":"#/$defs/Seq"},"expectedAttemptRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"acceptedAssignment":{"$ref":"#/$defs/AssignmentClaim"}},"required":["reportId","expectedTaskRevision","expectedAttemptRevision","expectedBindingGeneration","acceptedAssignment"],"additionalProperties":false};
const schema135 = {"type":"object","properties":{"messageId":{"type":"string","format":"uuid"},"messageRevision":{"$ref":"#/$defs/Seq"},"taskId":{"type":"string","format":"uuid"},"attemptId":{"type":"string","format":"uuid"},"contractRevision":{"$ref":"#/$defs/Seq"},"inputDigest":{"$ref":"#/$defs/Digest"},"bindingGeneration":{"$ref":"#/$defs/Seq"}},"required":["messageId","messageRevision","taskId","attemptId","contractRevision","inputDigest","bindingGeneration"],"additionalProperties":false};

function validate98(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate98.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.messageId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "messageId"},message:"must have required property '"+"messageId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.messageRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "messageRevision"},message:"must have required property '"+"messageRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.taskId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "taskId"},message:"must have required property '"+"taskId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.attemptId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "attemptId"},message:"must have required property '"+"attemptId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.contractRevision === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "contractRevision"},message:"must have required property '"+"contractRevision"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.inputDigest === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "inputDigest"},message:"must have required property '"+"inputDigest"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.bindingGeneration === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingGeneration"},message:"must have required property '"+"bindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
for(const key0 in data){
if(!(((((((key0 === "messageId") || (key0 === "messageRevision")) || (key0 === "taskId")) || (key0 === "attemptId")) || (key0 === "contractRevision")) || (key0 === "inputDigest")) || (key0 === "bindingGeneration"))){
const err7 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.messageId !== undefined){
let data0 = data.messageId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err8 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
else {
const err9 = {instancePath:instancePath+"/messageId",schemaPath:"#/properties/messageId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.messageRevision !== undefined){
let data1 = data.messageRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err10 = {instancePath:instancePath+"/messageRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
else {
const err11 = {instancePath:instancePath+"/messageRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.taskId !== undefined){
let data2 = data.taskId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err12 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
else {
const err13 = {instancePath:instancePath+"/taskId",schemaPath:"#/properties/taskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.attemptId !== undefined){
let data3 = data.attemptId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err14 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
else {
const err15 = {instancePath:instancePath+"/attemptId",schemaPath:"#/properties/attemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
if(data.contractRevision !== undefined){
let data4 = data.contractRevision;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err16 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
else {
const err17 = {instancePath:instancePath+"/contractRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
if(data.inputDigest !== undefined){
let data5 = data.inputDigest;
if(typeof data5 === "string"){
if(!pattern4.test(data5)){
const err18 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
else {
const err19 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
if(data.bindingGeneration !== undefined){
let data6 = data.bindingGeneration;
if(typeof data6 === "string"){
if(!pattern5.test(data6)){
const err20 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
else {
const err21 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
}
else {
const err22 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
validate98.errors = vErrors;
return errors === 0;
}
validate98.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate97(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate97.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.reportId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reportId"},message:"must have required property '"+"reportId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.expectedTaskRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedTaskRevision"},message:"must have required property '"+"expectedTaskRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedAttemptRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedAttemptRevision"},message:"must have required property '"+"expectedAttemptRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.expectedBindingGeneration === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedBindingGeneration"},message:"must have required property '"+"expectedBindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.acceptedAssignment === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptedAssignment"},message:"must have required property '"+"acceptedAssignment"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "reportId") || (key0 === "expectedTaskRevision")) || (key0 === "expectedAttemptRevision")) || (key0 === "expectedBindingGeneration")) || (key0 === "acceptedAssignment"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.reportId !== undefined){
let data0 = data.reportId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err6 = {instancePath:instancePath+"/reportId",schemaPath:"#/properties/reportId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
else {
const err7 = {instancePath:instancePath+"/reportId",schemaPath:"#/properties/reportId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.expectedTaskRevision !== undefined){
let data1 = data.expectedTaskRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err8 = {instancePath:instancePath+"/expectedTaskRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
else {
const err9 = {instancePath:instancePath+"/expectedTaskRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.expectedAttemptRevision !== undefined){
let data2 = data.expectedAttemptRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err10 = {instancePath:instancePath+"/expectedAttemptRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
else {
const err11 = {instancePath:instancePath+"/expectedAttemptRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.expectedBindingGeneration !== undefined){
let data3 = data.expectedBindingGeneration;
if(typeof data3 === "string"){
if(!pattern5.test(data3)){
const err12 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
else {
const err13 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.acceptedAssignment !== undefined){
if(!(validate98(data.acceptedAssignment, {instancePath:instancePath+"/acceptedAssignment",parentData:data,parentDataProperty:"acceptedAssignment",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate98.errors : vErrors.concat(validate98.errors);
errors = vErrors.length;
}
}
}
else {
const err14 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
validate97.errors = vErrors;
return errors === 0;
}
validate97.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate96(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate96.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("ACCEPT_TASK" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "ACCEPT_TASK"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate97(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate97.errors : vErrors.concat(validate97.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate96.errors = vErrors;
return errors === 0;
}
validate96.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema140 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"REPORT_RESULT"},"payload":{"oneOf":[{"$ref":"#/$defs/ReportResultPayload"},{"$ref":"#/$defs/ManagedResultPayload"}]}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema147 = {"type":"object","properties":{"resultId":{"type":"string","format":"uuid"}},"required":["resultId"],"additionalProperties":false};
const schema142 = {"type":"object","properties":{"reportId":{"type":"string","format":"uuid"},"expectedTaskRevision":{"$ref":"#/$defs/Seq"},"expectedAttemptRevision":{"$ref":"#/$defs/Seq"},"expectedContractRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"candidate":{"$ref":"#/$defs/Candidate"},"acceptedAssignment":{"anyOf":[{"$ref":"#/$defs/AssignmentClaim"},{"type":"null"}]}},"required":["reportId","expectedTaskRevision","expectedAttemptRevision","expectedContractRevision","expectedBindingGeneration","candidate","acceptedAssignment"],"additionalProperties":false};

function validate103(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate103.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.reportId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reportId"},message:"must have required property '"+"reportId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.expectedTaskRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedTaskRevision"},message:"must have required property '"+"expectedTaskRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedAttemptRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedAttemptRevision"},message:"must have required property '"+"expectedAttemptRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.expectedContractRevision === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedContractRevision"},message:"must have required property '"+"expectedContractRevision"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.expectedBindingGeneration === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedBindingGeneration"},message:"must have required property '"+"expectedBindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.candidate === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidate"},message:"must have required property '"+"candidate"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.acceptedAssignment === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptedAssignment"},message:"must have required property '"+"acceptedAssignment"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
for(const key0 in data){
if(!(((((((key0 === "reportId") || (key0 === "expectedTaskRevision")) || (key0 === "expectedAttemptRevision")) || (key0 === "expectedContractRevision")) || (key0 === "expectedBindingGeneration")) || (key0 === "candidate")) || (key0 === "acceptedAssignment"))){
const err7 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.reportId !== undefined){
let data0 = data.reportId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err8 = {instancePath:instancePath+"/reportId",schemaPath:"#/properties/reportId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
else {
const err9 = {instancePath:instancePath+"/reportId",schemaPath:"#/properties/reportId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.expectedTaskRevision !== undefined){
let data1 = data.expectedTaskRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err10 = {instancePath:instancePath+"/expectedTaskRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
else {
const err11 = {instancePath:instancePath+"/expectedTaskRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.expectedAttemptRevision !== undefined){
let data2 = data.expectedAttemptRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err12 = {instancePath:instancePath+"/expectedAttemptRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
else {
const err13 = {instancePath:instancePath+"/expectedAttemptRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.expectedContractRevision !== undefined){
let data3 = data.expectedContractRevision;
if(typeof data3 === "string"){
if(!pattern5.test(data3)){
const err14 = {instancePath:instancePath+"/expectedContractRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
else {
const err15 = {instancePath:instancePath+"/expectedContractRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
if(data.expectedBindingGeneration !== undefined){
let data4 = data.expectedBindingGeneration;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err16 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
else {
const err17 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
if(data.candidate !== undefined){
if(!(validate53(data.candidate, {instancePath:instancePath+"/candidate",parentData:data,parentDataProperty:"candidate",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate53.errors : vErrors.concat(validate53.errors);
errors = vErrors.length;
}
}
if(data.acceptedAssignment !== undefined){
let data6 = data.acceptedAssignment;
const _errs18 = errors;
let valid5 = false;
const _errs19 = errors;
if(!(validate98(data6, {instancePath:instancePath+"/acceptedAssignment",parentData:data,parentDataProperty:"acceptedAssignment",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate98.errors : vErrors.concat(validate98.errors);
errors = vErrors.length;
}
var _valid0 = _errs19 === errors;
valid5 = valid5 || _valid0;
const _errs20 = errors;
if(data6 !== null){
const err18 = {instancePath:instancePath+"/acceptedAssignment",schemaPath:"#/properties/acceptedAssignment/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
var _valid0 = _errs20 === errors;
valid5 = valid5 || _valid0;
if(!valid5){
const err19 = {instancePath:instancePath+"/acceptedAssignment",schemaPath:"#/properties/acceptedAssignment/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
else {
errors = _errs18;
if(vErrors !== null){
if(_errs18){
vErrors.length = _errs18;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err20 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
validate103.errors = vErrors;
return errors === 0;
}
validate103.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate102(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate102.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("REPORT_RESULT" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "REPORT_RESULT"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
let data4 = data.payload;
const _errs10 = errors;
let valid2 = false;
let passing0 = null;
const _errs11 = errors;
if(!(validate103(data4, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate103.errors : vErrors.concat(validate103.errors);
errors = vErrors.length;
}
var _valid0 = _errs11 === errors;
if(_valid0){
valid2 = true;
passing0 = 0;
var props0 = true;
}
const _errs12 = errors;
if(data4 && typeof data4 == "object" && !Array.isArray(data4)){
if(data4.resultId === undefined){
const err12 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ManagedResultPayload/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
for(const key1 in data4){
if(!(key1 === "resultId")){
const err13 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ManagedResultPayload/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key1},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data4.resultId !== undefined){
let data5 = data4.resultId;
if(typeof data5 === "string"){
if(!(formats0.test(data5))){
const err14 = {instancePath:instancePath+"/payload/resultId",schemaPath:"#/$defs/ManagedResultPayload/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
else {
const err15 = {instancePath:instancePath+"/payload/resultId",schemaPath:"#/$defs/ManagedResultPayload/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
}
else {
const err16 = {instancePath:instancePath+"/payload",schemaPath:"#/$defs/ManagedResultPayload/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
var _valid0 = _errs12 === errors;
if(_valid0 && valid2){
valid2 = false;
passing0 = [passing0, 1];
}
else {
if(_valid0){
valid2 = true;
passing0 = 1;
if(props0 !== true){
props0 = true;
}
}
}
if(!valid2){
const err17 = {instancePath:instancePath+"/payload",schemaPath:"#/properties/payload/oneOf",keyword:"oneOf",params:{passingSchemas: passing0},message:"must match exactly one schema in oneOf"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
else {
errors = _errs10;
if(vErrors !== null){
if(_errs10){
vErrors.length = _errs10;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err18 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
validate102.errors = vErrors;
return errors === 0;
}
validate102.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema148 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"REPORT_REVIEW"},"payload":{"$ref":"#/$defs/ReportReviewPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema150 = {"type":"object","properties":{"reportId":{"type":"string","format":"uuid"},"expectedReviewTaskRevision":{"$ref":"#/$defs/Seq"},"expectedReviewAttemptRevision":{"$ref":"#/$defs/Seq"},"expectedTargetTaskRevision":{"$ref":"#/$defs/Seq"},"expectedBindingGeneration":{"$ref":"#/$defs/Seq"},"review":{"$ref":"#/$defs/Review"}},"required":["reportId","expectedReviewTaskRevision","expectedReviewAttemptRevision","expectedTargetTaskRevision","expectedBindingGeneration","review"],"additionalProperties":false,"allOf":[{"type":"object","properties":{"review":{"type":"object","properties":{"status":{"const":"PENDING"},"acceptanceDisposition":{"type":"null"},"executionCloseout":{"const":"UNCONFIRMED"},"candidateIntegrity":{"const":"UNKNOWN"},"reviewerIdentity":{"const":"UNKNOWN"}},"required":["status","acceptanceDisposition","executionCloseout","candidateIntegrity","reviewerIdentity"]}}}],"description":"Untrusted reporter submits PENDING facts only; Host independently computes closeout, candidate integrity, reviewer identity, waiver authority and accepted disposition before publishing a final Review."};

function validate109(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate109.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.review !== undefined){
let data0 = data.review;
if(data0 && typeof data0 == "object" && !Array.isArray(data0)){
if(data0.status === undefined){
const err0 = {instancePath:instancePath+"/review",schemaPath:"#/allOf/0/properties/review/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data0.acceptanceDisposition === undefined){
const err1 = {instancePath:instancePath+"/review",schemaPath:"#/allOf/0/properties/review/required",keyword:"required",params:{missingProperty: "acceptanceDisposition"},message:"must have required property '"+"acceptanceDisposition"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data0.executionCloseout === undefined){
const err2 = {instancePath:instancePath+"/review",schemaPath:"#/allOf/0/properties/review/required",keyword:"required",params:{missingProperty: "executionCloseout"},message:"must have required property '"+"executionCloseout"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data0.candidateIntegrity === undefined){
const err3 = {instancePath:instancePath+"/review",schemaPath:"#/allOf/0/properties/review/required",keyword:"required",params:{missingProperty: "candidateIntegrity"},message:"must have required property '"+"candidateIntegrity"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data0.reviewerIdentity === undefined){
const err4 = {instancePath:instancePath+"/review",schemaPath:"#/allOf/0/properties/review/required",keyword:"required",params:{missingProperty: "reviewerIdentity"},message:"must have required property '"+"reviewerIdentity"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data0.status !== undefined){
if("PENDING" !== data0.status){
const err5 = {instancePath:instancePath+"/review/status",schemaPath:"#/allOf/0/properties/review/properties/status/const",keyword:"const",params:{allowedValue: "PENDING"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data0.acceptanceDisposition !== undefined){
if(data0.acceptanceDisposition !== null){
const err6 = {instancePath:instancePath+"/review/acceptanceDisposition",schemaPath:"#/allOf/0/properties/review/properties/acceptanceDisposition/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data0.executionCloseout !== undefined){
if("UNCONFIRMED" !== data0.executionCloseout){
const err7 = {instancePath:instancePath+"/review/executionCloseout",schemaPath:"#/allOf/0/properties/review/properties/executionCloseout/const",keyword:"const",params:{allowedValue: "UNCONFIRMED"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data0.candidateIntegrity !== undefined){
if("UNKNOWN" !== data0.candidateIntegrity){
const err8 = {instancePath:instancePath+"/review/candidateIntegrity",schemaPath:"#/allOf/0/properties/review/properties/candidateIntegrity/const",keyword:"const",params:{allowedValue: "UNKNOWN"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data0.reviewerIdentity !== undefined){
if("UNKNOWN" !== data0.reviewerIdentity){
const err9 = {instancePath:instancePath+"/review/reviewerIdentity",schemaPath:"#/allOf/0/properties/review/properties/reviewerIdentity/const",keyword:"const",params:{allowedValue: "UNKNOWN"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
}
else {
const err10 = {instancePath:instancePath+"/review",schemaPath:"#/allOf/0/properties/review/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
}
else {
const err11 = {instancePath,schemaPath:"#/allOf/0/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.reportId === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reportId"},message:"must have required property '"+"reportId"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.expectedReviewTaskRevision === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedReviewTaskRevision"},message:"must have required property '"+"expectedReviewTaskRevision"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.expectedReviewAttemptRevision === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedReviewAttemptRevision"},message:"must have required property '"+"expectedReviewAttemptRevision"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.expectedTargetTaskRevision === undefined){
const err15 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedTargetTaskRevision"},message:"must have required property '"+"expectedTargetTaskRevision"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(data.expectedBindingGeneration === undefined){
const err16 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedBindingGeneration"},message:"must have required property '"+"expectedBindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.review === undefined){
const err17 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "review"},message:"must have required property '"+"review"+"'"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
for(const key0 in data){
if(!((((((key0 === "reportId") || (key0 === "expectedReviewTaskRevision")) || (key0 === "expectedReviewAttemptRevision")) || (key0 === "expectedTargetTaskRevision")) || (key0 === "expectedBindingGeneration")) || (key0 === "review"))){
const err18 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.reportId !== undefined){
let data6 = data.reportId;
if(typeof data6 === "string"){
if(!(formats0.test(data6))){
const err19 = {instancePath:instancePath+"/reportId",schemaPath:"#/properties/reportId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/reportId",schemaPath:"#/properties/reportId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.expectedReviewTaskRevision !== undefined){
let data7 = data.expectedReviewTaskRevision;
if(typeof data7 === "string"){
if(!pattern5.test(data7)){
const err21 = {instancePath:instancePath+"/expectedReviewTaskRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
}
else {
const err22 = {instancePath:instancePath+"/expectedReviewTaskRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.expectedReviewAttemptRevision !== undefined){
let data8 = data.expectedReviewAttemptRevision;
if(typeof data8 === "string"){
if(!pattern5.test(data8)){
const err23 = {instancePath:instancePath+"/expectedReviewAttemptRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
else {
const err24 = {instancePath:instancePath+"/expectedReviewAttemptRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
if(data.expectedTargetTaskRevision !== undefined){
let data9 = data.expectedTargetTaskRevision;
if(typeof data9 === "string"){
if(!pattern5.test(data9)){
const err25 = {instancePath:instancePath+"/expectedTargetTaskRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
else {
const err26 = {instancePath:instancePath+"/expectedTargetTaskRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data.expectedBindingGeneration !== undefined){
let data10 = data.expectedBindingGeneration;
if(typeof data10 === "string"){
if(!pattern5.test(data10)){
const err27 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
else {
const err28 = {instancePath:instancePath+"/expectedBindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
if(data.review !== undefined){
if(!(validate55(data.review, {instancePath:instancePath+"/review",parentData:data,parentDataProperty:"review",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate55.errors : vErrors.concat(validate55.errors);
errors = vErrors.length;
}
}
}
else {
const err29 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
validate109.errors = vErrors;
return errors === 0;
}
validate109.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate108(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate108.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("REPORT_REVIEW" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "REPORT_REVIEW"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate109(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate109.errors : vErrors.concat(validate109.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate108.errors = vErrors;
return errors === 0;
}
validate108.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema155 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"PREPARE_AND_ACTIVATE_WORKFLOW"},"payload":{"$ref":"#/$defs/PrepareAndActivateWorkflowPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema157 = {"type":"object","properties":{"profileId":{"type":"string","format":"uuid","description":"Existing immutable wf_profile_snapshot.profile_id that belongs to exactly this workflow; never a host-global profile id and never an id this command creates."},"workspaceId":{"type":"string","format":"uuid","description":"Stable id of the physically prepared workspace record bound to this workflow, host and project; never a workspace_copies id and never a client supplied path."},"acceptanceMode":{"type":"string","enum":["TOOL_ACK","BOUNDARY_MANIFEST","RESTRICTED_TWO_TURN"],"description":"Frozen acceptance-evidence mode for the first task. All three public modes stay legal; this slice accepts only BOUNDARY_MANIFEST and the value must equal the selected profile mode, otherwise 409 CAPABILITY_UNVERIFIED."},"acceptanceRequirements":{"type":"array","minItems":1,"maxItems":64,"items":{"$ref":"#/$defs/AcceptanceRequirementInput"},"description":"Ordered 1..64 explicitly supplied requirement entries registered as the current acceptance requirements in this transaction; order and full text are preserved and the keys must be unique across the array."},"taskTitle":{"type":"string","minLength":1,"maxLength":200,"pattern":"\\S","description":"Contract title of the first task, 1..200 characters and non-blank. It is stored in the task-contract snapshot, not in a wf_task title column."},"reason":{"type":"string","minLength":1,"maxLength":200,"pattern":"\\S","description":"Optional audit reason, 1..200 characters and non-blank when present. Omitting it stays omitted in the canonical command digest; an explicit null is a 400, not an omission."}},"required":["profileId","workspaceId","acceptanceMode","acceptanceRequirements","taskTitle"],"additionalProperties":false,"description":"Prepare-and-activate payload: select the qualified profile and the prepared workspace, register the current acceptance requirements and the first task title. Client supplied task, attempt, binding, actor, run, source, reservation, host, epoch, qualification and approval fields are not part of this contract and are rejected as unknown members."};
const schema158 = {"type":"object","properties":{"key":{"type":"string","minLength":1,"maxLength":200,"pattern":"\\S","description":"Stable requirement key, 1..200 characters and non-blank. Keys must be unique within acceptanceRequirements; that cross-item rule is enforced by the request parser and the requirement-set record, not by this schema."},"text":{"type":"string","minLength":1,"maxLength":4096,"pattern":"\\S","description":"The requirement text exactly as submitted, 1..4096 characters and non-blank. Registering it is a requirement input, never a QA pass and never business acceptance."}},"required":["key","text"],"additionalProperties":false,"description":"One explicitly supplied acceptance requirement. Only key and text are accepted; any other member is a 400 INVALID_REQUEST."};
const pattern82 = new RegExp("\\S", "u");

function validate114(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate114.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.profileId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "profileId"},message:"must have required property '"+"profileId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.workspaceId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workspaceId"},message:"must have required property '"+"workspaceId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.acceptanceMode === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceMode"},message:"must have required property '"+"acceptanceMode"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.acceptanceRequirements === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceRequirements"},message:"must have required property '"+"acceptanceRequirements"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.taskTitle === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "taskTitle"},message:"must have required property '"+"taskTitle"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!((((((key0 === "profileId") || (key0 === "workspaceId")) || (key0 === "acceptanceMode")) || (key0 === "acceptanceRequirements")) || (key0 === "taskTitle")) || (key0 === "reason"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.profileId !== undefined){
let data0 = data.profileId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err6 = {instancePath:instancePath+"/profileId",schemaPath:"#/properties/profileId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
else {
const err7 = {instancePath:instancePath+"/profileId",schemaPath:"#/properties/profileId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.workspaceId !== undefined){
let data1 = data.workspaceId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err8 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
else {
const err9 = {instancePath:instancePath+"/workspaceId",schemaPath:"#/properties/workspaceId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.acceptanceMode !== undefined){
let data2 = data.acceptanceMode;
if(typeof data2 !== "string"){
const err10 = {instancePath:instancePath+"/acceptanceMode",schemaPath:"#/properties/acceptanceMode/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(!(((data2 === "TOOL_ACK") || (data2 === "BOUNDARY_MANIFEST")) || (data2 === "RESTRICTED_TWO_TURN"))){
const err11 = {instancePath:instancePath+"/acceptanceMode",schemaPath:"#/properties/acceptanceMode/enum",keyword:"enum",params:{allowedValues: schema157.properties.acceptanceMode.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.acceptanceRequirements !== undefined){
let data3 = data.acceptanceRequirements;
if(Array.isArray(data3)){
if(data3.length > 64){
const err12 = {instancePath:instancePath+"/acceptanceRequirements",schemaPath:"#/properties/acceptanceRequirements/maxItems",keyword:"maxItems",params:{limit: 64},message:"must NOT have more than 64 items"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data3.length < 1){
const err13 = {instancePath:instancePath+"/acceptanceRequirements",schemaPath:"#/properties/acceptanceRequirements/minItems",keyword:"minItems",params:{limit: 1},message:"must NOT have fewer than 1 items"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
const len0 = data3.length;
for(let i0=0; i0<len0; i0++){
let data4 = data3[i0];
if(data4 && typeof data4 == "object" && !Array.isArray(data4)){
if(data4.key === undefined){
const err14 = {instancePath:instancePath+"/acceptanceRequirements/" + i0,schemaPath:"#/$defs/AcceptanceRequirementInput/required",keyword:"required",params:{missingProperty: "key"},message:"must have required property '"+"key"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data4.text === undefined){
const err15 = {instancePath:instancePath+"/acceptanceRequirements/" + i0,schemaPath:"#/$defs/AcceptanceRequirementInput/required",keyword:"required",params:{missingProperty: "text"},message:"must have required property '"+"text"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
for(const key1 in data4){
if(!((key1 === "key") || (key1 === "text"))){
const err16 = {instancePath:instancePath+"/acceptanceRequirements/" + i0,schemaPath:"#/$defs/AcceptanceRequirementInput/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key1},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data4.key !== undefined){
let data5 = data4.key;
if(typeof data5 === "string"){
if(func1(data5) > 200){
const err17 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/key",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/key/maxLength",keyword:"maxLength",params:{limit: 200},message:"must NOT have more than 200 characters"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(func1(data5) < 1){
const err18 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/key",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/key/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
if(!pattern82.test(data5)){
const err19 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/key",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/key/pattern",keyword:"pattern",params:{pattern: "\\S"},message:"must match pattern \""+"\\S"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/key",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/key/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data4.text !== undefined){
let data6 = data4.text;
if(typeof data6 === "string"){
if(func1(data6) > 4096){
const err21 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/text",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/text/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(func1(data6) < 1){
const err22 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/text",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/text/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
if(!pattern82.test(data6)){
const err23 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/text",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/text/pattern",keyword:"pattern",params:{pattern: "\\S"},message:"must match pattern \""+"\\S"+"\""};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
else {
const err24 = {instancePath:instancePath+"/acceptanceRequirements/" + i0+"/text",schemaPath:"#/$defs/AcceptanceRequirementInput/properties/text/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
}
else {
const err25 = {instancePath:instancePath+"/acceptanceRequirements/" + i0,schemaPath:"#/$defs/AcceptanceRequirementInput/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
}
else {
const err26 = {instancePath:instancePath+"/acceptanceRequirements",schemaPath:"#/properties/acceptanceRequirements/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data.taskTitle !== undefined){
let data7 = data.taskTitle;
if(typeof data7 === "string"){
if(func1(data7) > 200){
const err27 = {instancePath:instancePath+"/taskTitle",schemaPath:"#/properties/taskTitle/maxLength",keyword:"maxLength",params:{limit: 200},message:"must NOT have more than 200 characters"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
if(func1(data7) < 1){
const err28 = {instancePath:instancePath+"/taskTitle",schemaPath:"#/properties/taskTitle/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
if(!pattern82.test(data7)){
const err29 = {instancePath:instancePath+"/taskTitle",schemaPath:"#/properties/taskTitle/pattern",keyword:"pattern",params:{pattern: "\\S"},message:"must match pattern \""+"\\S"+"\""};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
else {
const err30 = {instancePath:instancePath+"/taskTitle",schemaPath:"#/properties/taskTitle/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.reason !== undefined){
let data8 = data.reason;
if(typeof data8 === "string"){
if(func1(data8) > 200){
const err31 = {instancePath:instancePath+"/reason",schemaPath:"#/properties/reason/maxLength",keyword:"maxLength",params:{limit: 200},message:"must NOT have more than 200 characters"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
if(func1(data8) < 1){
const err32 = {instancePath:instancePath+"/reason",schemaPath:"#/properties/reason/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
if(!pattern82.test(data8)){
const err33 = {instancePath:instancePath+"/reason",schemaPath:"#/properties/reason/pattern",keyword:"pattern",params:{pattern: "\\S"},message:"must match pattern \""+"\\S"+"\""};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
else {
const err34 = {instancePath:instancePath+"/reason",schemaPath:"#/properties/reason/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
}
else {
const err35 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
validate114.errors = vErrors;
return errors === 0;
}
validate114.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate113(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate113.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("PREPARE_AND_ACTIVATE_WORKFLOW" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "PREPARE_AND_ACTIVATE_WORKFLOW"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate114(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate114.errors : vErrors.concat(validate114.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate113.errors = vErrors;
return errors === 0;
}
validate113.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema159 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"ASSIGN_QA"},"payload":{"$ref":"#/$defs/AssignQaPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema161 = {"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"credentialDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"expiresAt":{"type":"string","format":"date-time"}},"required":["resultId","candidateRevision","credentialDigest","environmentDigest","expiresAt"],"additionalProperties":false};

function validate118(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate118.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.resultId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.candidateRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateRevision"},message:"must have required property '"+"candidateRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.credentialDigest === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "credentialDigest"},message:"must have required property '"+"credentialDigest"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.environmentDigest === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "environmentDigest"},message:"must have required property '"+"environmentDigest"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.expiresAt === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expiresAt"},message:"must have required property '"+"expiresAt"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "resultId") || (key0 === "candidateRevision")) || (key0 === "credentialDigest")) || (key0 === "environmentDigest")) || (key0 === "expiresAt"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.resultId !== undefined){
let data0 = data.resultId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err6 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
else {
const err7 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.candidateRevision !== undefined){
let data1 = data.candidateRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err8 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
else {
const err9 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.credentialDigest !== undefined){
let data2 = data.credentialDigest;
if(typeof data2 === "string"){
if(!pattern4.test(data2)){
const err10 = {instancePath:instancePath+"/credentialDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
else {
const err11 = {instancePath:instancePath+"/credentialDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.environmentDigest !== undefined){
let data3 = data.environmentDigest;
if(typeof data3 === "string"){
if(!pattern4.test(data3)){
const err12 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
else {
const err13 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
if(data.expiresAt !== undefined){
let data4 = data.expiresAt;
if(typeof data4 === "string"){
if(!(formats8.validate(data4))){
const err14 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
else {
const err15 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
}
else {
const err16 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
validate118.errors = vErrors;
return errors === 0;
}
validate118.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate117(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate117.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("ASSIGN_QA" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "ASSIGN_QA"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate118(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate118.errors : vErrors.concat(validate118.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate117.errors = vErrors;
return errors === 0;
}
validate117.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema165 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"REQUEST_REWORK"},"payload":{"$ref":"#/$defs/CandidateControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};
const schema167 = {"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"}},"required":["resultId","candidateRevision"],"additionalProperties":false};

function validate122(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate122.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.resultId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.candidateRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateRevision"},message:"must have required property '"+"candidateRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
for(const key0 in data){
if(!((key0 === "resultId") || (key0 === "candidateRevision"))){
const err2 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
}
if(data.resultId !== undefined){
let data0 = data.resultId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err3 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
else {
const err4 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
if(data.candidateRevision !== undefined){
let data1 = data.candidateRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err5 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
else {
const err6 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
}
else {
const err7 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
validate122.errors = vErrors;
return errors === 0;
}
validate122.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate121(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate121.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("REQUEST_REWORK" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "REQUEST_REWORK"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate122(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate122.errors : vErrors.concat(validate122.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate121.errors = vErrors;
return errors === 0;
}
validate121.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema169 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"TAKE_OVER"},"payload":{"$ref":"#/$defs/CandidateControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};

function validate125(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate125.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("TAKE_OVER" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "TAKE_OVER"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate122(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate122.errors : vErrors.concat(validate122.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate125.errors = vErrors;
return errors === 0;
}
validate125.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema171 = {"type":"object","properties":{"schemaVersion":{"const":1},"commandId":{"type":"string","format":"uuid"},"expectedEntityRevision":{"$ref":"#/$defs/Seq"},"type":{"const":"RETURN_CONTROL"},"payload":{"$ref":"#/$defs/CandidateControlPayload"}},"required":["schemaVersion","commandId","expectedEntityRevision","type","payload"],"additionalProperties":false};

function validate128(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate128.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.commandId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "commandId"},message:"must have required property '"+"commandId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.expectedEntityRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expectedEntityRevision"},message:"must have required property '"+"expectedEntityRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.type === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "type"},message:"must have required property '"+"type"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.payload === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "payload"},message:"must have required property '"+"payload"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "schemaVersion") || (key0 === "commandId")) || (key0 === "expectedEntityRevision")) || (key0 === "type")) || (key0 === "payload"))){
const err5 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err6 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.commandId !== undefined){
let data1 = data.commandId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err7 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/commandId",schemaPath:"#/properties/commandId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.expectedEntityRevision !== undefined){
let data2 = data.expectedEntityRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/expectedEntityRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.type !== undefined){
if("RETURN_CONTROL" !== data.type){
const err11 = {instancePath:instancePath+"/type",schemaPath:"#/properties/type/const",keyword:"const",params:{allowedValue: "RETURN_CONTROL"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
if(data.payload !== undefined){
if(!(validate122(data.payload, {instancePath:instancePath+"/payload",parentData:data,parentDataProperty:"payload",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate122.errors : vErrors.concat(validate122.errors);
errors = vErrors.length;
}
}
}
else {
const err12 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
validate128.errors = vErrors;
return errors === 0;
}
validate128.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate75(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate75.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs0 = errors;
let valid0 = false;
let passing0 = null;
const _errs1 = errors;
if(!(validate76(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate76.errors : vErrors.concat(validate76.errors);
errors = vErrors.length;
}
var _valid0 = _errs1 === errors;
if(_valid0){
valid0 = true;
passing0 = 0;
var props0 = true;
}
const _errs2 = errors;
if(!(validate82(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate82.errors : vErrors.concat(validate82.errors);
errors = vErrors.length;
}
var _valid0 = _errs2 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 1];
}
else {
if(_valid0){
valid0 = true;
passing0 = 1;
if(props0 !== true){
props0 = true;
}
}
const _errs3 = errors;
if(!(validate86(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate86.errors : vErrors.concat(validate86.errors);
errors = vErrors.length;
}
var _valid0 = _errs3 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 2];
}
else {
if(_valid0){
valid0 = true;
passing0 = 2;
if(props0 !== true){
props0 = true;
}
}
const _errs4 = errors;
if(!(validate90(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate90.errors : vErrors.concat(validate90.errors);
errors = vErrors.length;
}
var _valid0 = _errs4 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 3];
}
else {
if(_valid0){
valid0 = true;
passing0 = 3;
if(props0 !== true){
props0 = true;
}
}
const _errs5 = errors;
if(!(validate92(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate92.errors : vErrors.concat(validate92.errors);
errors = vErrors.length;
}
var _valid0 = _errs5 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 4];
}
else {
if(_valid0){
valid0 = true;
passing0 = 4;
if(props0 !== true){
props0 = true;
}
}
const _errs6 = errors;
if(!(validate94(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate94.errors : vErrors.concat(validate94.errors);
errors = vErrors.length;
}
var _valid0 = _errs6 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 5];
}
else {
if(_valid0){
valid0 = true;
passing0 = 5;
if(props0 !== true){
props0 = true;
}
}
const _errs7 = errors;
if(!(validate96(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate96.errors : vErrors.concat(validate96.errors);
errors = vErrors.length;
}
var _valid0 = _errs7 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 6];
}
else {
if(_valid0){
valid0 = true;
passing0 = 6;
if(props0 !== true){
props0 = true;
}
}
const _errs8 = errors;
if(!(validate102(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate102.errors : vErrors.concat(validate102.errors);
errors = vErrors.length;
}
var _valid0 = _errs8 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 7];
}
else {
if(_valid0){
valid0 = true;
passing0 = 7;
if(props0 !== true){
props0 = true;
}
}
const _errs9 = errors;
if(!(validate108(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate108.errors : vErrors.concat(validate108.errors);
errors = vErrors.length;
}
var _valid0 = _errs9 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 8];
}
else {
if(_valid0){
valid0 = true;
passing0 = 8;
if(props0 !== true){
props0 = true;
}
}
const _errs10 = errors;
if(!(validate113(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate113.errors : vErrors.concat(validate113.errors);
errors = vErrors.length;
}
var _valid0 = _errs10 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 9];
}
else {
if(_valid0){
valid0 = true;
passing0 = 9;
if(props0 !== true){
props0 = true;
}
}
const _errs11 = errors;
if(!(validate117(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate117.errors : vErrors.concat(validate117.errors);
errors = vErrors.length;
}
var _valid0 = _errs11 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 10];
}
else {
if(_valid0){
valid0 = true;
passing0 = 10;
if(props0 !== true){
props0 = true;
}
}
const _errs12 = errors;
if(!(validate121(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate121.errors : vErrors.concat(validate121.errors);
errors = vErrors.length;
}
var _valid0 = _errs12 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 11];
}
else {
if(_valid0){
valid0 = true;
passing0 = 11;
if(props0 !== true){
props0 = true;
}
}
const _errs13 = errors;
if(!(validate125(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate125.errors : vErrors.concat(validate125.errors);
errors = vErrors.length;
}
var _valid0 = _errs13 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 12];
}
else {
if(_valid0){
valid0 = true;
passing0 = 12;
if(props0 !== true){
props0 = true;
}
}
const _errs14 = errors;
if(!(validate128(data, {instancePath,parentData,parentDataProperty,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate128.errors : vErrors.concat(validate128.errors);
errors = vErrors.length;
}
var _valid0 = _errs14 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 13];
}
else {
if(_valid0){
valid0 = true;
passing0 = 13;
if(props0 !== true){
props0 = true;
}
}
}
}
}
}
}
}
}
}
}
}
}
}
}
if(!valid0){
const err0 = {instancePath,schemaPath:"#/oneOf",keyword:"oneOf",params:{passingSchemas: passing0},message:"must match exactly one schema in oneOf"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
else {
errors = _errs0;
if(vErrors !== null){
if(_errs0){
vErrors.length = _errs0;
}
else {
vErrors = null;
}
}
}
validate75.errors = vErrors;
evaluated0.props = props0;
return errors === 0;
}
validate75.evaluated = {"dynamicProps":true,"dynamicItems":false};

const schema173 = {"type":"object","additionalProperties":false,"required":["id","label","isDefault"],"properties":{"id":{"type":"string","minLength":1},"label":{"type":"string","minLength":1},"description":{"type":["string","null"]},"isDefault":{"type":"boolean"},"thoughtLevels":{"type":"array","description":"This model's own thinking levels. Present on model entries only; the provider's list is not a global menu.","items":{"$ref":"#/$defs/CatalogEntry"}}}};
const wrapper0 = {validate: validate133};

function validate133(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate133.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.id === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "id"},message:"must have required property '"+"id"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.label === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "label"},message:"must have required property '"+"label"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.isDefault === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "isDefault"},message:"must have required property '"+"isDefault"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
for(const key0 in data){
if(!(((((key0 === "id") || (key0 === "label")) || (key0 === "description")) || (key0 === "isDefault")) || (key0 === "thoughtLevels"))){
const err3 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
}
if(data.id !== undefined){
let data0 = data.id;
if(typeof data0 === "string"){
if(func1(data0) < 1){
const err4 = {instancePath:instancePath+"/id",schemaPath:"#/properties/id/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
}
else {
const err5 = {instancePath:instancePath+"/id",schemaPath:"#/properties/id/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
if(data.label !== undefined){
let data1 = data.label;
if(typeof data1 === "string"){
if(func1(data1) < 1){
const err6 = {instancePath:instancePath+"/label",schemaPath:"#/properties/label/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
else {
const err7 = {instancePath:instancePath+"/label",schemaPath:"#/properties/label/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
if(data.description !== undefined){
let data2 = data.description;
if((typeof data2 !== "string") && (data2 !== null)){
const err8 = {instancePath:instancePath+"/description",schemaPath:"#/properties/description/type",keyword:"type",params:{type: schema173.properties.description.type},message:"must be string,null"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.isDefault !== undefined){
if(typeof data.isDefault !== "boolean"){
const err9 = {instancePath:instancePath+"/isDefault",schemaPath:"#/properties/isDefault/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
if(data.thoughtLevels !== undefined){
let data4 = data.thoughtLevels;
if(Array.isArray(data4)){
const len0 = data4.length;
for(let i0=0; i0<len0; i0++){
if(!(wrapper0.validate(data4[i0], {instancePath:instancePath+"/thoughtLevels/" + i0,parentData:data4,parentDataProperty:i0,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? wrapper0.validate.errors : vErrors.concat(wrapper0.validate.errors);
errors = vErrors.length;
}
}
}
else {
const err10 = {instancePath:instancePath+"/thoughtLevels",schemaPath:"#/properties/thoughtLevels/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
}
else {
const err11 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
validate133.errors = vErrors;
return errors === 0;
}
validate133.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema174 = {"type":"object","properties":{"schemaVersion":{"const":1},"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"executionContextId":{"type":"string","format":"uuid"},"manifestDigest":{"$ref":"#/$defs/Digest"},"sourceRevision":{"type":"string","minLength":1,"maxLength":4096},"baseRevision":{"type":"string","minLength":1,"maxLength":4096},"inputDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"entries":{"type":"array","items":{"$ref":"#/$defs/ArtifactEntry"}},"complete":{"type":"boolean"},"createdAt":{"type":"string","format":"date-time"},"originKind":{"enum":["MANAGED_RUN","MANUAL_RETURN"]},"originatingRunId":{"type":"string","format":"uuid"}},"required":["schemaVersion","resultId","candidateRevision","executionContextId","manifestDigest","sourceRevision","baseRevision","inputDigest","environmentDigest","entries","complete","createdAt"],"additionalProperties":true,"dependentRequired":{"originKind":["originatingRunId"],"originatingRunId":["originKind"]},"description":"Immutable, authorized manifest; paths are relative, contained and normalized by Host; digest covers canonical manifest excluding manifestDigest."};
const schema179 = {"type":"object","properties":{"path":{"type":"string","minLength":1,"maxLength":4096},"digest":{"$ref":"#/$defs/Digest"},"sizeBytes":{"$ref":"#/$defs/Seq"},"kind":{"type":"string","enum":["FILE","LOG","PATCH","UNTRACKED_INPUT"]}},"required":["path","digest","sizeBytes","kind"],"additionalProperties":true};

function validate136(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate136.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.path === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "path"},message:"must have required property '"+"path"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.digest === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "digest"},message:"must have required property '"+"digest"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.sizeBytes === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "sizeBytes"},message:"must have required property '"+"sizeBytes"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.kind === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "kind"},message:"must have required property '"+"kind"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.path !== undefined){
let data0 = data.path;
if(typeof data0 === "string"){
if(func1(data0) > 4096){
const err4 = {instancePath:instancePath+"/path",schemaPath:"#/properties/path/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(func1(data0) < 1){
const err5 = {instancePath:instancePath+"/path",schemaPath:"#/properties/path/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
}
else {
const err6 = {instancePath:instancePath+"/path",schemaPath:"#/properties/path/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.digest !== undefined){
let data1 = data.digest;
if(typeof data1 === "string"){
if(!pattern4.test(data1)){
const err7 = {instancePath:instancePath+"/digest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/digest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.sizeBytes !== undefined){
let data2 = data.sizeBytes;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err9 = {instancePath:instancePath+"/sizeBytes",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/sizeBytes",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.kind !== undefined){
let data3 = data.kind;
if(typeof data3 !== "string"){
const err11 = {instancePath:instancePath+"/kind",schemaPath:"#/properties/kind/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(!((((data3 === "FILE") || (data3 === "LOG")) || (data3 === "PATCH")) || (data3 === "UNTRACKED_INPUT"))){
const err12 = {instancePath:instancePath+"/kind",schemaPath:"#/properties/kind/enum",keyword:"enum",params:{allowedValues: schema179.properties.kind.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
}
else {
const err13 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
validate136.errors = vErrors;
return errors === 0;
}
validate136.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate135(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate135.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.resultId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.candidateRevision === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateRevision"},message:"must have required property '"+"candidateRevision"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.executionContextId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "executionContextId"},message:"must have required property '"+"executionContextId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.manifestDigest === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "manifestDigest"},message:"must have required property '"+"manifestDigest"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.sourceRevision === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "sourceRevision"},message:"must have required property '"+"sourceRevision"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.baseRevision === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "baseRevision"},message:"must have required property '"+"baseRevision"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.inputDigest === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "inputDigest"},message:"must have required property '"+"inputDigest"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.environmentDigest === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "environmentDigest"},message:"must have required property '"+"environmentDigest"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.entries === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "entries"},message:"must have required property '"+"entries"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.complete === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "complete"},message:"must have required property '"+"complete"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.createdAt === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "createdAt"},message:"must have required property '"+"createdAt"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err12 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.resultId !== undefined){
let data1 = data.resultId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err13 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.candidateRevision !== undefined){
let data2 = data.candidateRevision;
if(typeof data2 === "string"){
if(!pattern5.test(data2)){
const err15 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
else {
const err16 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
}
if(data.executionContextId !== undefined){
let data3 = data.executionContextId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err17 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/executionContextId",schemaPath:"#/properties/executionContextId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.manifestDigest !== undefined){
let data4 = data.manifestDigest;
if(typeof data4 === "string"){
if(!pattern4.test(data4)){
const err19 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
else {
const err20 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
if(data.sourceRevision !== undefined){
let data5 = data.sourceRevision;
if(typeof data5 === "string"){
if(func1(data5) > 4096){
const err21 = {instancePath:instancePath+"/sourceRevision",schemaPath:"#/properties/sourceRevision/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(func1(data5) < 1){
const err22 = {instancePath:instancePath+"/sourceRevision",schemaPath:"#/properties/sourceRevision/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
else {
const err23 = {instancePath:instancePath+"/sourceRevision",schemaPath:"#/properties/sourceRevision/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
if(data.baseRevision !== undefined){
let data6 = data.baseRevision;
if(typeof data6 === "string"){
if(func1(data6) > 4096){
const err24 = {instancePath:instancePath+"/baseRevision",schemaPath:"#/properties/baseRevision/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(func1(data6) < 1){
const err25 = {instancePath:instancePath+"/baseRevision",schemaPath:"#/properties/baseRevision/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
else {
const err26 = {instancePath:instancePath+"/baseRevision",schemaPath:"#/properties/baseRevision/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data.inputDigest !== undefined){
let data7 = data.inputDigest;
if(typeof data7 === "string"){
if(!pattern4.test(data7)){
const err27 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
else {
const err28 = {instancePath:instancePath+"/inputDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
if(data.environmentDigest !== undefined){
let data8 = data.environmentDigest;
if(typeof data8 === "string"){
if(!pattern4.test(data8)){
const err29 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
else {
const err30 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.entries !== undefined){
let data9 = data.entries;
if(Array.isArray(data9)){
const len0 = data9.length;
for(let i0=0; i0<len0; i0++){
if(!(validate136(data9[i0], {instancePath:instancePath+"/entries/" + i0,parentData:data9,parentDataProperty:i0,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate136.errors : vErrors.concat(validate136.errors);
errors = vErrors.length;
}
}
}
else {
const err31 = {instancePath:instancePath+"/entries",schemaPath:"#/properties/entries/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
if(data.complete !== undefined){
if(typeof data.complete !== "boolean"){
const err32 = {instancePath:instancePath+"/complete",schemaPath:"#/properties/complete/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
if(data.createdAt !== undefined){
let data12 = data.createdAt;
if(typeof data12 === "string"){
if(!(formats8.validate(data12))){
const err33 = {instancePath:instancePath+"/createdAt",schemaPath:"#/properties/createdAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
else {
const err34 = {instancePath:instancePath+"/createdAt",schemaPath:"#/properties/createdAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
if(data.originKind !== undefined){
let data13 = data.originKind;
if(!((data13 === "MANAGED_RUN") || (data13 === "MANUAL_RETURN"))){
const err35 = {instancePath:instancePath+"/originKind",schemaPath:"#/properties/originKind/enum",keyword:"enum",params:{allowedValues: schema174.properties.originKind.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
}
if(data.originatingRunId !== undefined){
let data14 = data.originatingRunId;
if(typeof data14 === "string"){
if(!(formats0.test(data14))){
const err36 = {instancePath:instancePath+"/originatingRunId",schemaPath:"#/properties/originatingRunId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
else {
const err37 = {instancePath:instancePath+"/originatingRunId",schemaPath:"#/properties/originatingRunId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
if(data.originKind !== undefined){
if(data.originatingRunId === undefined){
const err38 = {instancePath,schemaPath:"#/dependentRequired",keyword:"dependentRequired",params:{property: "originKind",
    missingProperty: "originatingRunId",
    depsCount: 1,
    deps: "originatingRunId"},message:"must have property originatingRunId when property originKind is present"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
if(data.originatingRunId !== undefined){
if(data.originKind === undefined){
const err39 = {instancePath,schemaPath:"#/dependentRequired",keyword:"dependentRequired",params:{property: "originatingRunId",
    missingProperty: "originKind",
    depsCount: 1,
    deps: "originKind"},message:"must have property originKind when property originatingRunId is present"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
}
}
else {
const err40 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
validate135.errors = vErrors;
return errors === 0;
}
validate135.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema182 = {"type":"object","properties":{"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"manifestDigest":{"$ref":"#/$defs/Digest"},"content":{"type":"string","maxLength":262144},"truncated":{"type":"boolean"},"binaryPaths":{"type":"array","items":{"type":"string","minLength":1,"maxLength":4096}},"expiresAt":{"anyOf":[{"type":"string","format":"date-time"},{"type":"null"}]}},"required":["resultId","candidateRevision","manifestDigest","content","truncated","binaryPaths","expiresAt"],"additionalProperties":true};

function validate139(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate139.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.resultId === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.candidateRevision === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateRevision"},message:"must have required property '"+"candidateRevision"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.manifestDigest === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "manifestDigest"},message:"must have required property '"+"manifestDigest"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.content === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "content"},message:"must have required property '"+"content"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.truncated === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "truncated"},message:"must have required property '"+"truncated"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.binaryPaths === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "binaryPaths"},message:"must have required property '"+"binaryPaths"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.expiresAt === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expiresAt"},message:"must have required property '"+"expiresAt"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.resultId !== undefined){
let data0 = data.resultId;
if(typeof data0 === "string"){
if(!(formats0.test(data0))){
const err7 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
}
else {
const err8 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
}
if(data.candidateRevision !== undefined){
let data1 = data.candidateRevision;
if(typeof data1 === "string"){
if(!pattern5.test(data1)){
const err9 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
}
else {
const err10 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.manifestDigest !== undefined){
let data2 = data.manifestDigest;
if(typeof data2 === "string"){
if(!pattern4.test(data2)){
const err11 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
}
else {
const err12 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
}
if(data.content !== undefined){
let data3 = data.content;
if(typeof data3 === "string"){
if(func1(data3) > 262144){
const err13 = {instancePath:instancePath+"/content",schemaPath:"#/properties/content/maxLength",keyword:"maxLength",params:{limit: 262144},message:"must NOT have more than 262144 characters"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
}
else {
const err14 = {instancePath:instancePath+"/content",schemaPath:"#/properties/content/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.truncated !== undefined){
if(typeof data.truncated !== "boolean"){
const err15 = {instancePath:instancePath+"/truncated",schemaPath:"#/properties/truncated/type",keyword:"type",params:{type: "boolean"},message:"must be boolean"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
}
if(data.binaryPaths !== undefined){
let data5 = data.binaryPaths;
if(Array.isArray(data5)){
const len0 = data5.length;
for(let i0=0; i0<len0; i0++){
let data6 = data5[i0];
if(typeof data6 === "string"){
if(func1(data6) > 4096){
const err16 = {instancePath:instancePath+"/binaryPaths/" + i0,schemaPath:"#/properties/binaryPaths/items/maxLength",keyword:"maxLength",params:{limit: 4096},message:"must NOT have more than 4096 characters"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(func1(data6) < 1){
const err17 = {instancePath:instancePath+"/binaryPaths/" + i0,schemaPath:"#/properties/binaryPaths/items/minLength",keyword:"minLength",params:{limit: 1},message:"must NOT have fewer than 1 characters"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
}
else {
const err18 = {instancePath:instancePath+"/binaryPaths/" + i0,schemaPath:"#/properties/binaryPaths/items/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
}
else {
const err19 = {instancePath:instancePath+"/binaryPaths",schemaPath:"#/properties/binaryPaths/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
}
if(data.expiresAt !== undefined){
let data7 = data.expiresAt;
const _errs19 = errors;
let valid5 = false;
const _errs20 = errors;
if(typeof data7 === "string"){
if(!(formats8.validate(data7))){
const err20 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/anyOf/0/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
}
else {
const err21 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/anyOf/0/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
var _valid0 = _errs20 === errors;
valid5 = valid5 || _valid0;
const _errs22 = errors;
if(data7 !== null){
const err22 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
var _valid0 = _errs22 === errors;
valid5 = valid5 || _valid0;
if(!valid5){
const err23 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
else {
errors = _errs19;
if(vErrors !== null){
if(_errs19){
vErrors.length = _errs19;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err24 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
validate139.errors = vErrors;
return errors === 0;
}
validate139.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};

const schema185 = {"type":"object","properties":{"schemaVersion":{"const":1},"projectId":{"type":"string","format":"uuid"},"workflowId":{"type":"string","format":"uuid"},"resultId":{"type":"string","format":"uuid"},"candidateRevision":{"$ref":"#/$defs/Seq"},"manifestDigest":{"$ref":"#/$defs/Digest"},"acceptanceDigest":{"$ref":"#/$defs/Digest"},"environmentDigest":{"$ref":"#/$defs/Digest"},"reviewTaskId":{"type":"string","format":"uuid"},"reviewAttemptId":{"type":"string","format":"uuid"},"reviewTargetTaskId":{"type":"string","format":"uuid"},"reviewerBindingId":{"type":"string","format":"uuid"},"reviewTaskRevision":{"$ref":"#/$defs/Seq"},"reviewAttemptRevision":{"$ref":"#/$defs/Seq"},"targetTaskRevision":{"$ref":"#/$defs/Seq"},"bindingGeneration":{"$ref":"#/$defs/Seq"},"workflowRevision":{"$ref":"#/$defs/Seq"},"status":{"enum":["ASSIGNED","CLAIMED","REJECTED","DELIVERED","STALE"]},"expiresAt":{"type":"string","format":"date-time"},"checks":{"type":"array","items":{"$ref":"#/$defs/Check"}},"acceptedAssignment":{"$ref":"#/$defs/AssignmentClaim"},"review":{"anyOf":[{"$ref":"#/$defs/Review"},{"type":"null"}]}},"required":["schemaVersion","projectId","workflowId","resultId","candidateRevision","manifestDigest","acceptanceDigest","environmentDigest","reviewTaskId","reviewAttemptId","reviewTargetTaskId","reviewerBindingId","reviewTaskRevision","reviewAttemptRevision","targetTaskRevision","bindingGeneration","workflowRevision","status","expiresAt","checks","acceptedAssignment","review"],"additionalProperties":false};

function validate141(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
let vErrors = null;
let errors = 0;
const evaluated0 = validate141.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.schemaVersion === undefined){
const err0 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "schemaVersion"},message:"must have required property '"+"schemaVersion"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.projectId === undefined){
const err1 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "projectId"},message:"must have required property '"+"projectId"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.workflowId === undefined){
const err2 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowId"},message:"must have required property '"+"workflowId"+"'"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
if(data.resultId === undefined){
const err3 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "resultId"},message:"must have required property '"+"resultId"+"'"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
if(data.candidateRevision === undefined){
const err4 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "candidateRevision"},message:"must have required property '"+"candidateRevision"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.manifestDigest === undefined){
const err5 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "manifestDigest"},message:"must have required property '"+"manifestDigest"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.acceptanceDigest === undefined){
const err6 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptanceDigest"},message:"must have required property '"+"acceptanceDigest"+"'"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
if(data.environmentDigest === undefined){
const err7 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "environmentDigest"},message:"must have required property '"+"environmentDigest"+"'"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
if(data.reviewTaskId === undefined){
const err8 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewTaskId"},message:"must have required property '"+"reviewTaskId"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.reviewAttemptId === undefined){
const err9 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewAttemptId"},message:"must have required property '"+"reviewAttemptId"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.reviewTargetTaskId === undefined){
const err10 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewTargetTaskId"},message:"must have required property '"+"reviewTargetTaskId"+"'"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
if(data.reviewerBindingId === undefined){
const err11 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewerBindingId"},message:"must have required property '"+"reviewerBindingId"+"'"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
if(data.reviewTaskRevision === undefined){
const err12 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewTaskRevision"},message:"must have required property '"+"reviewTaskRevision"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.reviewAttemptRevision === undefined){
const err13 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "reviewAttemptRevision"},message:"must have required property '"+"reviewAttemptRevision"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.targetTaskRevision === undefined){
const err14 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "targetTaskRevision"},message:"must have required property '"+"targetTaskRevision"+"'"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
if(data.bindingGeneration === undefined){
const err15 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "bindingGeneration"},message:"must have required property '"+"bindingGeneration"+"'"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
if(data.workflowRevision === undefined){
const err16 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "workflowRevision"},message:"must have required property '"+"workflowRevision"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.status === undefined){
const err17 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "status"},message:"must have required property '"+"status"+"'"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(data.expiresAt === undefined){
const err18 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "expiresAt"},message:"must have required property '"+"expiresAt"+"'"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
if(data.checks === undefined){
const err19 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "checks"},message:"must have required property '"+"checks"+"'"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
if(data.acceptedAssignment === undefined){
const err20 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "acceptedAssignment"},message:"must have required property '"+"acceptedAssignment"+"'"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(data.review === undefined){
const err21 = {instancePath,schemaPath:"#/required",keyword:"required",params:{missingProperty: "review"},message:"must have required property '"+"review"+"'"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
for(const key0 in data){
if(!(func105.call(schema185.properties, key0))){
const err22 = {instancePath,schemaPath:"#/additionalProperties",keyword:"additionalProperties",params:{additionalProperty: key0},message:"must NOT have additional properties"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.schemaVersion !== undefined){
if(1 !== data.schemaVersion){
const err23 = {instancePath:instancePath+"/schemaVersion",schemaPath:"#/properties/schemaVersion/const",keyword:"const",params:{allowedValue: 1},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
}
if(data.projectId !== undefined){
let data1 = data.projectId;
if(typeof data1 === "string"){
if(!(formats0.test(data1))){
const err24 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
}
else {
const err25 = {instancePath:instancePath+"/projectId",schemaPath:"#/properties/projectId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
}
if(data.workflowId !== undefined){
let data2 = data.workflowId;
if(typeof data2 === "string"){
if(!(formats0.test(data2))){
const err26 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
else {
const err27 = {instancePath:instancePath+"/workflowId",schemaPath:"#/properties/workflowId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
}
if(data.resultId !== undefined){
let data3 = data.resultId;
if(typeof data3 === "string"){
if(!(formats0.test(data3))){
const err28 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
}
else {
const err29 = {instancePath:instancePath+"/resultId",schemaPath:"#/properties/resultId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
}
if(data.candidateRevision !== undefined){
let data4 = data.candidateRevision;
if(typeof data4 === "string"){
if(!pattern5.test(data4)){
const err30 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
else {
const err31 = {instancePath:instancePath+"/candidateRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
}
if(data.manifestDigest !== undefined){
let data5 = data.manifestDigest;
if(typeof data5 === "string"){
if(!pattern4.test(data5)){
const err32 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
}
else {
const err33 = {instancePath:instancePath+"/manifestDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
}
if(data.acceptanceDigest !== undefined){
let data6 = data.acceptanceDigest;
if(typeof data6 === "string"){
if(!pattern4.test(data6)){
const err34 = {instancePath:instancePath+"/acceptanceDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
else {
const err35 = {instancePath:instancePath+"/acceptanceDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
}
if(data.environmentDigest !== undefined){
let data7 = data.environmentDigest;
if(typeof data7 === "string"){
if(!pattern4.test(data7)){
const err36 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/pattern",keyword:"pattern",params:{pattern: "^sha256:[0-9a-f]{64}$"},message:"must match pattern \""+"^sha256:[0-9a-f]{64}$"+"\""};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
}
else {
const err37 = {instancePath:instancePath+"/environmentDigest",schemaPath:"#/$defs/Digest/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
}
if(data.reviewTaskId !== undefined){
let data8 = data.reviewTaskId;
if(typeof data8 === "string"){
if(!(formats0.test(data8))){
const err38 = {instancePath:instancePath+"/reviewTaskId",schemaPath:"#/properties/reviewTaskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
else {
const err39 = {instancePath:instancePath+"/reviewTaskId",schemaPath:"#/properties/reviewTaskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
}
if(data.reviewAttemptId !== undefined){
let data9 = data.reviewAttemptId;
if(typeof data9 === "string"){
if(!(formats0.test(data9))){
const err40 = {instancePath:instancePath+"/reviewAttemptId",schemaPath:"#/properties/reviewAttemptId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
}
else {
const err41 = {instancePath:instancePath+"/reviewAttemptId",schemaPath:"#/properties/reviewAttemptId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
}
if(data.reviewTargetTaskId !== undefined){
let data10 = data.reviewTargetTaskId;
if(typeof data10 === "string"){
if(!(formats0.test(data10))){
const err42 = {instancePath:instancePath+"/reviewTargetTaskId",schemaPath:"#/properties/reviewTargetTaskId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
else {
const err43 = {instancePath:instancePath+"/reviewTargetTaskId",schemaPath:"#/properties/reviewTargetTaskId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
}
if(data.reviewerBindingId !== undefined){
let data11 = data.reviewerBindingId;
if(typeof data11 === "string"){
if(!(formats0.test(data11))){
const err44 = {instancePath:instancePath+"/reviewerBindingId",schemaPath:"#/properties/reviewerBindingId/format",keyword:"format",params:{format: "uuid"},message:"must match format \""+"uuid"+"\""};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
}
else {
const err45 = {instancePath:instancePath+"/reviewerBindingId",schemaPath:"#/properties/reviewerBindingId/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
}
if(data.reviewTaskRevision !== undefined){
let data12 = data.reviewTaskRevision;
if(typeof data12 === "string"){
if(!pattern5.test(data12)){
const err46 = {instancePath:instancePath+"/reviewTaskRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
}
else {
const err47 = {instancePath:instancePath+"/reviewTaskRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
}
if(data.reviewAttemptRevision !== undefined){
let data13 = data.reviewAttemptRevision;
if(typeof data13 === "string"){
if(!pattern5.test(data13)){
const err48 = {instancePath:instancePath+"/reviewAttemptRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
}
else {
const err49 = {instancePath:instancePath+"/reviewAttemptRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err49];
}
else {
vErrors.push(err49);
}
errors++;
}
}
if(data.targetTaskRevision !== undefined){
let data14 = data.targetTaskRevision;
if(typeof data14 === "string"){
if(!pattern5.test(data14)){
const err50 = {instancePath:instancePath+"/targetTaskRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err50];
}
else {
vErrors.push(err50);
}
errors++;
}
}
else {
const err51 = {instancePath:instancePath+"/targetTaskRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err51];
}
else {
vErrors.push(err51);
}
errors++;
}
}
if(data.bindingGeneration !== undefined){
let data15 = data.bindingGeneration;
if(typeof data15 === "string"){
if(!pattern5.test(data15)){
const err52 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err52];
}
else {
vErrors.push(err52);
}
errors++;
}
}
else {
const err53 = {instancePath:instancePath+"/bindingGeneration",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err53];
}
else {
vErrors.push(err53);
}
errors++;
}
}
if(data.workflowRevision !== undefined){
let data16 = data.workflowRevision;
if(typeof data16 === "string"){
if(!pattern5.test(data16)){
const err54 = {instancePath:instancePath+"/workflowRevision",schemaPath:"#/$defs/Seq/pattern",keyword:"pattern",params:{pattern: "^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"},message:"must match pattern \""+"^(?:0|[1-9][0-9]{0,17}|[1-8][0-9]{18}|9[0-1][0-9]{17}|92[0-1][0-9]{16}|922[0-2][0-9]{15}|9223[0-2][0-9]{14}|92233[0-6][0-9]{13}|922337[0-1][0-9]{12}|92233720[0-2][0-9]{10}|922337203[0-5][0-9]{9}|9223372036[0-7][0-9]{8}|92233720368[0-4][0-9]{7}|922337203685[0-3][0-9]{6}|9223372036854[0-6][0-9]{5}|92233720368547[0-6][0-9]{4}|922337203685477[0-4][0-9]{3}|9223372036854775[0-7][0-9]{2}|922337203685477580[0-6]|9223372036854775807)$"+"\""};
if(vErrors === null){
vErrors = [err54];
}
else {
vErrors.push(err54);
}
errors++;
}
}
else {
const err55 = {instancePath:instancePath+"/workflowRevision",schemaPath:"#/$defs/Seq/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err55];
}
else {
vErrors.push(err55);
}
errors++;
}
}
if(data.status !== undefined){
let data17 = data.status;
if(!(((((data17 === "ASSIGNED") || (data17 === "CLAIMED")) || (data17 === "REJECTED")) || (data17 === "DELIVERED")) || (data17 === "STALE"))){
const err56 = {instancePath:instancePath+"/status",schemaPath:"#/properties/status/enum",keyword:"enum",params:{allowedValues: schema185.properties.status.enum},message:"must be equal to one of the allowed values"};
if(vErrors === null){
vErrors = [err56];
}
else {
vErrors.push(err56);
}
errors++;
}
}
if(data.expiresAt !== undefined){
let data18 = data.expiresAt;
if(typeof data18 === "string"){
if(!(formats8.validate(data18))){
const err57 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/format",keyword:"format",params:{format: "date-time"},message:"must match format \""+"date-time"+"\""};
if(vErrors === null){
vErrors = [err57];
}
else {
vErrors.push(err57);
}
errors++;
}
}
else {
const err58 = {instancePath:instancePath+"/expiresAt",schemaPath:"#/properties/expiresAt/type",keyword:"type",params:{type: "string"},message:"must be string"};
if(vErrors === null){
vErrors = [err58];
}
else {
vErrors.push(err58);
}
errors++;
}
}
if(data.checks !== undefined){
let data19 = data.checks;
if(Array.isArray(data19)){
const len0 = data19.length;
for(let i0=0; i0<len0; i0++){
if(!(validate56(data19[i0], {instancePath:instancePath+"/checks/" + i0,parentData:data19,parentDataProperty:i0,rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate56.errors : vErrors.concat(validate56.errors);
errors = vErrors.length;
}
}
}
else {
const err59 = {instancePath:instancePath+"/checks",schemaPath:"#/properties/checks/type",keyword:"type",params:{type: "array"},message:"must be array"};
if(vErrors === null){
vErrors = [err59];
}
else {
vErrors.push(err59);
}
errors++;
}
}
if(data.acceptedAssignment !== undefined){
if(!(validate98(data.acceptedAssignment, {instancePath:instancePath+"/acceptedAssignment",parentData:data,parentDataProperty:"acceptedAssignment",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate98.errors : vErrors.concat(validate98.errors);
errors = vErrors.length;
}
}
if(data.review !== undefined){
let data22 = data.review;
const _errs52 = errors;
let valid12 = false;
const _errs53 = errors;
if(!(validate55(data22, {instancePath:instancePath+"/review",parentData:data,parentDataProperty:"review",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate55.errors : vErrors.concat(validate55.errors);
errors = vErrors.length;
}
var _valid0 = _errs53 === errors;
valid12 = valid12 || _valid0;
const _errs54 = errors;
if(data22 !== null){
const err60 = {instancePath:instancePath+"/review",schemaPath:"#/properties/review/anyOf/1/type",keyword:"type",params:{type: "null"},message:"must be null"};
if(vErrors === null){
vErrors = [err60];
}
else {
vErrors.push(err60);
}
errors++;
}
var _valid0 = _errs54 === errors;
valid12 = valid12 || _valid0;
if(!valid12){
const err61 = {instancePath:instancePath+"/review",schemaPath:"#/properties/review/anyOf",keyword:"anyOf",params:{},message:"must match a schema in anyOf"};
if(vErrors === null){
vErrors = [err61];
}
else {
vErrors.push(err61);
}
errors++;
}
else {
errors = _errs52;
if(vErrors !== null){
if(_errs52){
vErrors.length = _errs52;
}
else {
vErrors = null;
}
}
}
}
}
else {
const err62 = {instancePath,schemaPath:"#/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err62];
}
else {
vErrors.push(err62);
}
errors++;
}
validate141.errors = vErrors;
return errors === 0;
}
validate141.evaluated = {"props":true,"dynamicProps":false,"dynamicItems":false};


function validate20(data, {instancePath="", parentData, parentDataProperty, rootData=data, dynamicAnchors={}}={}){
/*# sourceURL="urn:workflow:runtime-roots" */;
let vErrors = null;
let errors = 0;
const evaluated0 = validate20.evaluated;
if(evaluated0.dynamicProps){
evaluated0.props = undefined;
}
if(evaluated0.dynamicItems){
evaluated0.items = undefined;
}
const _errs0 = errors;
let valid0 = false;
let passing0 = null;
const _errs1 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err0 = {instancePath,schemaPath:"#/oneOf/0/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err0];
}
else {
vErrors.push(err0);
}
errors++;
}
if(data.value === undefined){
const err1 = {instancePath,schemaPath:"#/oneOf/0/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err1];
}
else {
vErrors.push(err1);
}
errors++;
}
if(data.name !== undefined){
if("WorkflowCommandReceipt" !== data.name){
const err2 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/0/properties/name/const",keyword:"const",params:{allowedValue: "WorkflowCommandReceipt"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err2];
}
else {
vErrors.push(err2);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate21(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate21.errors : vErrors.concat(validate21.errors);
errors = vErrors.length;
}
}
}
else {
const err3 = {instancePath,schemaPath:"#/oneOf/0/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err3];
}
else {
vErrors.push(err3);
}
errors++;
}
var _valid0 = _errs1 === errors;
if(_valid0){
valid0 = true;
passing0 = 0;
var props0 = {};
props0.name = true;
props0.value = true;
}
const _errs5 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err4 = {instancePath,schemaPath:"#/oneOf/1/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err4];
}
else {
vErrors.push(err4);
}
errors++;
}
if(data.value === undefined){
const err5 = {instancePath,schemaPath:"#/oneOf/1/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err5];
}
else {
vErrors.push(err5);
}
errors++;
}
if(data.name !== undefined){
if("SnapshotPage" !== data.name){
const err6 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/1/properties/name/const",keyword:"const",params:{allowedValue: "SnapshotPage"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err6];
}
else {
vErrors.push(err6);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate23(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate23.errors : vErrors.concat(validate23.errors);
errors = vErrors.length;
}
}
}
else {
const err7 = {instancePath,schemaPath:"#/oneOf/1/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err7];
}
else {
vErrors.push(err7);
}
errors++;
}
var _valid0 = _errs5 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 1];
}
else {
if(_valid0){
valid0 = true;
passing0 = 1;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs9 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err8 = {instancePath,schemaPath:"#/oneOf/2/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err8];
}
else {
vErrors.push(err8);
}
errors++;
}
if(data.value === undefined){
const err9 = {instancePath,schemaPath:"#/oneOf/2/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err9];
}
else {
vErrors.push(err9);
}
errors++;
}
if(data.name !== undefined){
if("EventPage" !== data.name){
const err10 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/2/properties/name/const",keyword:"const",params:{allowedValue: "EventPage"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err10];
}
else {
vErrors.push(err10);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate63(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate63.errors : vErrors.concat(validate63.errors);
errors = vErrors.length;
}
}
}
else {
const err11 = {instancePath,schemaPath:"#/oneOf/2/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err11];
}
else {
vErrors.push(err11);
}
errors++;
}
var _valid0 = _errs9 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 2];
}
else {
if(_valid0){
valid0 = true;
passing0 = 2;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs13 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err12 = {instancePath,schemaPath:"#/oneOf/3/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err12];
}
else {
vErrors.push(err12);
}
errors++;
}
if(data.value === undefined){
const err13 = {instancePath,schemaPath:"#/oneOf/3/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err13];
}
else {
vErrors.push(err13);
}
errors++;
}
if(data.name !== undefined){
if("WorkflowEvent" !== data.name){
const err14 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/3/properties/name/const",keyword:"const",params:{allowedValue: "WorkflowEvent"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err14];
}
else {
vErrors.push(err14);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate64(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate64.errors : vErrors.concat(validate64.errors);
errors = vErrors.length;
}
}
}
else {
const err15 = {instancePath,schemaPath:"#/oneOf/3/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err15];
}
else {
vErrors.push(err15);
}
errors++;
}
var _valid0 = _errs13 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 3];
}
else {
if(_valid0){
valid0 = true;
passing0 = 3;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs17 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err16 = {instancePath,schemaPath:"#/oneOf/4/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err16];
}
else {
vErrors.push(err16);
}
errors++;
}
if(data.value === undefined){
const err17 = {instancePath,schemaPath:"#/oneOf/4/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err17];
}
else {
vErrors.push(err17);
}
errors++;
}
if(data.name !== undefined){
if("SnapshotEntity" !== data.name){
const err18 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/4/properties/name/const",keyword:"const",params:{allowedValue: "SnapshotEntity"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err18];
}
else {
vErrors.push(err18);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate24(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate24.errors : vErrors.concat(validate24.errors);
errors = vErrors.length;
}
}
}
else {
const err19 = {instancePath,schemaPath:"#/oneOf/4/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err19];
}
else {
vErrors.push(err19);
}
errors++;
}
var _valid0 = _errs17 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 4];
}
else {
if(_valid0){
valid0 = true;
passing0 = 4;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs21 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err20 = {instancePath,schemaPath:"#/oneOf/5/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err20];
}
else {
vErrors.push(err20);
}
errors++;
}
if(data.value === undefined){
const err21 = {instancePath,schemaPath:"#/oneOf/5/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err21];
}
else {
vErrors.push(err21);
}
errors++;
}
if(data.name !== undefined){
if("WorkflowError" !== data.name){
const err22 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/5/properties/name/const",keyword:"const",params:{allowedValue: "WorkflowError"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err22];
}
else {
vErrors.push(err22);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate70(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate70.errors : vErrors.concat(validate70.errors);
errors = vErrors.length;
}
}
}
else {
const err23 = {instancePath,schemaPath:"#/oneOf/5/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err23];
}
else {
vErrors.push(err23);
}
errors++;
}
var _valid0 = _errs21 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 5];
}
else {
if(_valid0){
valid0 = true;
passing0 = 5;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs25 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err24 = {instancePath,schemaPath:"#/oneOf/6/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err24];
}
else {
vErrors.push(err24);
}
errors++;
}
if(data.value === undefined){
const err25 = {instancePath,schemaPath:"#/oneOf/6/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err25];
}
else {
vErrors.push(err25);
}
errors++;
}
if(data.name !== undefined){
if("Command" !== data.name){
const err26 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/6/properties/name/const",keyword:"const",params:{allowedValue: "Command"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err26];
}
else {
vErrors.push(err26);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate75(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate75.errors : vErrors.concat(validate75.errors);
errors = vErrors.length;
}
}
}
else {
const err27 = {instancePath,schemaPath:"#/oneOf/6/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err27];
}
else {
vErrors.push(err27);
}
errors++;
}
var _valid0 = _errs25 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 6];
}
else {
if(_valid0){
valid0 = true;
passing0 = 6;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs29 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err28 = {instancePath,schemaPath:"#/oneOf/7/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err28];
}
else {
vErrors.push(err28);
}
errors++;
}
if(data.value === undefined){
const err29 = {instancePath,schemaPath:"#/oneOf/7/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err29];
}
else {
vErrors.push(err29);
}
errors++;
}
if(data.name !== undefined){
if("NativeDecision" !== data.name){
const err30 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/7/properties/name/const",keyword:"const",params:{allowedValue: "NativeDecision"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err30];
}
else {
vErrors.push(err30);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate51(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate51.errors : vErrors.concat(validate51.errors);
errors = vErrors.length;
}
}
}
else {
const err31 = {instancePath,schemaPath:"#/oneOf/7/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err31];
}
else {
vErrors.push(err31);
}
errors++;
}
var _valid0 = _errs29 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 7];
}
else {
if(_valid0){
valid0 = true;
passing0 = 7;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs33 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err32 = {instancePath,schemaPath:"#/oneOf/8/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err32];
}
else {
vErrors.push(err32);
}
errors++;
}
if(data.value === undefined){
const err33 = {instancePath,schemaPath:"#/oneOf/8/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err33];
}
else {
vErrors.push(err33);
}
errors++;
}
if(data.name !== undefined){
if("CatalogEntry" !== data.name){
const err34 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/8/properties/name/const",keyword:"const",params:{allowedValue: "CatalogEntry"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err34];
}
else {
vErrors.push(err34);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate133(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate133.errors : vErrors.concat(validate133.errors);
errors = vErrors.length;
}
}
}
else {
const err35 = {instancePath,schemaPath:"#/oneOf/8/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err35];
}
else {
vErrors.push(err35);
}
errors++;
}
var _valid0 = _errs33 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 8];
}
else {
if(_valid0){
valid0 = true;
passing0 = 8;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs37 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err36 = {instancePath,schemaPath:"#/oneOf/9/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err36];
}
else {
vErrors.push(err36);
}
errors++;
}
if(data.value === undefined){
const err37 = {instancePath,schemaPath:"#/oneOf/9/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err37];
}
else {
vErrors.push(err37);
}
errors++;
}
if(data.name !== undefined){
if("ArtifactManifest" !== data.name){
const err38 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/9/properties/name/const",keyword:"const",params:{allowedValue: "ArtifactManifest"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err38];
}
else {
vErrors.push(err38);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate135(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate135.errors : vErrors.concat(validate135.errors);
errors = vErrors.length;
}
}
}
else {
const err39 = {instancePath,schemaPath:"#/oneOf/9/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err39];
}
else {
vErrors.push(err39);
}
errors++;
}
var _valid0 = _errs37 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 9];
}
else {
if(_valid0){
valid0 = true;
passing0 = 9;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs41 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err40 = {instancePath,schemaPath:"#/oneOf/10/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err40];
}
else {
vErrors.push(err40);
}
errors++;
}
if(data.value === undefined){
const err41 = {instancePath,schemaPath:"#/oneOf/10/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err41];
}
else {
vErrors.push(err41);
}
errors++;
}
if(data.name !== undefined){
if("CandidateDiff" !== data.name){
const err42 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/10/properties/name/const",keyword:"const",params:{allowedValue: "CandidateDiff"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err42];
}
else {
vErrors.push(err42);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate139(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate139.errors : vErrors.concat(validate139.errors);
errors = vErrors.length;
}
}
}
else {
const err43 = {instancePath,schemaPath:"#/oneOf/10/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err43];
}
else {
vErrors.push(err43);
}
errors++;
}
var _valid0 = _errs41 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 10];
}
else {
if(_valid0){
valid0 = true;
passing0 = 10;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
const _errs45 = errors;
if(data && typeof data == "object" && !Array.isArray(data)){
if(data.name === undefined){
const err44 = {instancePath,schemaPath:"#/oneOf/11/required",keyword:"required",params:{missingProperty: "name"},message:"must have required property '"+"name"+"'"};
if(vErrors === null){
vErrors = [err44];
}
else {
vErrors.push(err44);
}
errors++;
}
if(data.value === undefined){
const err45 = {instancePath,schemaPath:"#/oneOf/11/required",keyword:"required",params:{missingProperty: "value"},message:"must have required property '"+"value"+"'"};
if(vErrors === null){
vErrors = [err45];
}
else {
vErrors.push(err45);
}
errors++;
}
if(data.name !== undefined){
if("WorkflowQaAssignment" !== data.name){
const err46 = {instancePath:instancePath+"/name",schemaPath:"#/oneOf/11/properties/name/const",keyword:"const",params:{allowedValue: "WorkflowQaAssignment"},message:"must be equal to constant"};
if(vErrors === null){
vErrors = [err46];
}
else {
vErrors.push(err46);
}
errors++;
}
}
if(data.value !== undefined){
if(!(validate141(data.value, {instancePath:instancePath+"/value",parentData:data,parentDataProperty:"value",rootData,dynamicAnchors}))){
vErrors = vErrors === null ? validate141.errors : vErrors.concat(validate141.errors);
errors = vErrors.length;
}
}
}
else {
const err47 = {instancePath,schemaPath:"#/oneOf/11/type",keyword:"type",params:{type: "object"},message:"must be object"};
if(vErrors === null){
vErrors = [err47];
}
else {
vErrors.push(err47);
}
errors++;
}
var _valid0 = _errs45 === errors;
if(_valid0 && valid0){
valid0 = false;
passing0 = [passing0, 11];
}
else {
if(_valid0){
valid0 = true;
passing0 = 11;
if(props0 !== true){
props0 = props0 || {};
props0.name = true;
props0.value = true;
}
}
}
}
}
}
}
}
}
}
}
}
}
if(!valid0){
const err48 = {instancePath,schemaPath:"#/oneOf",keyword:"oneOf",params:{passingSchemas: passing0},message:"must match exactly one schema in oneOf"};
if(vErrors === null){
vErrors = [err48];
}
else {
vErrors.push(err48);
}
errors++;
}
else {
errors = _errs0;
if(vErrors !== null){
if(_errs0){
vErrors.length = _errs0;
}
else {
vErrors = null;
}
}
}
validate20.errors = vErrors;
evaluated0.props = props0;
return errors === 0;
}
validate20.evaluated = {"dynamicProps":true,"dynamicItems":false};

export const WORKFLOW_VALIDATOR_ROOTS = ["WorkflowCommandReceipt","SnapshotPage","EventPage","WorkflowEvent","SnapshotEntity","WorkflowError","Command","NativeDecision","CatalogEntry","ArtifactManifest","CandidateDiff","WorkflowQaAssignment"];
