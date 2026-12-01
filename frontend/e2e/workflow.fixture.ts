/**
 * FE-00 contract fixtures: candidate.3 command/receipt/error/event shapes.
 *
 * <p>Every positive fixture is typed by the generated contract (`components['schemas']`), so a renamed or
 * removed field fails `tsc`, not only the runtime schema check. Negative/invalid fixtures are deliberately
 * plain JSON (`unknown`): the schema test must reject them without a TypeScript cast making them look valid.
 * This file contains no known-invalid object presented as expected-valid; candidate.3's former known
 * defects are now real rejection fixtures.
 *
 * <p>This is test data for the frontend contract layer only. It is not a product API, does not prove a
 * backend exists, and does not carry real host/account/workspace values.
 */
import type {components} from '../src/api/generated/contracts';

type S = components['schemas'];

const digest = (letter: string): string => `sha256:${letter.repeat(64)}`;
const id = (tail: number): string => `00000000-0000-4000-8000-${String(tail).padStart(12, '0')}`;

export const WORKFLOW_IDS = Object.freeze({
    hostId: id(6),
    projectId: id(2),
    workflowId: id(7),
    snapshotId: id(8),
    taskId: id(11),
    attemptId: id(12),
    resultId: id(24),
    executionContextId: id(34),
    reviewTaskId: id(25),
    reviewAttemptId: id(26),
    reviewerBindingId: id(27),
});

export const createCommand: S['Command'] = {
    schemaVersion: 1,
    commandId: id(1),
    expectedEntityRevision: '0',
    type: 'CREATE_WORKFLOW',
    payload: {
        projectId: WORKFLOW_IDS.projectId,
        title: 'Implement bounded task',
        authorization: {
            goalLineageId: id(3),
            authorizationGrantId: id(4),
            budgetScopeId: id(5),
            approvedScope: 'Implement the bounded task',
            maxCalls: 10,
            maxAttempts: 5,
            maxWallSeconds: 3600,
            maxTasks: 5,
            maxArtifactBytes: '1000000',
            maxContextTokens: null,
            maxCost: null,
            currency: null,
        },
    },
};

export const postMessageCommand: S['Command'] = {
    schemaVersion: 1,
    commandId: id(22),
    expectedEntityRevision: '1',
    type: 'POST_MESSAGE',
    payload: {
        taskId: WORKFLOW_IDS.taskId,
        attemptId: WORKFLOW_IDS.attemptId,
        text: 'Continue within scope',
        expectedContractRevision: '1',
        expectedBindingGeneration: '2',
        requestedMode: 'NEXT_SAFE_BOUNDARY',
    },
};

/** The sequence is intentionally above 2^53; the receipt keeps it as a decimal string. */
export const receipt: S['WorkflowCommandReceipt'] = {
    schemaVersion: 1,
    hostId: WORKFLOW_IDS.hostId,
    projectId: WORKFLOW_IDS.projectId,
    workflowId: WORKFLOW_IDS.workflowId,
    commandId: id(1),
    commandType: 'CREATE_WORKFLOW',
    payloadDigest: digest('6'),
    status: 'PERSISTED',
    persistedAt: '2026-11-07T00:00:00Z',
    entityRevision: '1',
    workflowSeq: '9007199254740993',
    messageId: null,
    queueItemId: null,
    receiptUrl: `/api/projects/${WORKFLOW_IDS.projectId}/workflows/${WORKFLOW_IDS.workflowId}/commands/${id(1)}`,
};

export const workflow: S['Workflow'] = {
    workflowId: WORKFLOW_IDS.workflowId,
    projectId: WORKFLOW_IDS.projectId,
    hostId: WORKFLOW_IDS.hostId,
    lifecycle: 'ACTIVE',
    outcome: null,
    phase: 'EXECUTION',
    displayStatus: 'IN_PROGRESS',
    entityRevision: '1',
    dispatchPaused: false,
    // Candidate.3: authoritative complete count for the whole workflow, not the page's loaded items.
    activeCount: 1,
    recoveryState: 'NONE',
    blockers: [],
    allowedActions: [
        {action: 'POST_MESSAGE', enabled: false, reasonCode: 'CAPABILITY_UNVERIFIED',
            expectedEntityRevision: '1'},
    ],
};

export const snapshotPage1: S['SnapshotPage'] = {
    schemaVersion: 1,
    hostId: WORKFLOW_IDS.hostId,
    workflowId: WORKFLOW_IDS.workflowId,
    snapshotId: WORKFLOW_IDS.snapshotId,
    appliedWorkflowSeq: '9007199254740993',
    coverage: ['WORKFLOW', 'TASK', 'ATTEMPT', 'TURN', 'BINDING', 'PROFILE', 'WORKSPACE',
        'DELIVERY', 'QUESTION', 'NATIVE_DECISION', 'CANDIDATE', 'REVIEW', 'BUDGET'],
    items: [{kind: 'WORKFLOW', value: workflow}],
    complete: false,
    nextCursor: 'opaque-page-2',
    expiresAt: '2026-11-07T00:15:00Z',
};

export const snapshotPage2: S['SnapshotPage'] = {
    ...snapshotPage1,
    items: [],
    complete: true,
    nextCursor: null,
};

export const workflowEvent: S['WorkflowEvent'] = {
    schemaVersion: 1,
    eventId: id(9),
    hostId: WORKFLOW_IDS.hostId,
    workflowId: WORKFLOW_IDS.workflowId,
    workflowSeq: '9007199254740994',
    causationId: id(1),
    occurredAt: '2026-11-07T00:00:00Z',
    type: 'ENTITY_UPSERTED',
    entity: {
        kind: 'WORKFLOW',
        value: {...workflow, entityRevision: '2'},
    },
};

export const eventPage: S['EventPage'] = {
    schemaVersion: 1,
    hostId: WORKFLOW_IDS.hostId,
    workflowId: WORKFLOW_IDS.workflowId,
    afterSeq: '9007199254740993',
    events: [workflowEvent],
    nextCursor: null,
    complete: true,
    expiresAt: '2026-11-07T00:15:00Z',
};

export const eventsQueries: Record<'first' | 'next', S['EventsQuery']> = {
    first: {afterSeq: '9007199254740993'},
    next: {cursor: 'opaque-page'},
};

/** nativeRef keeps the JSON type: 0 and "0" are different values, never a stringified identity. */
export const nativeDecisions: Record<'numberZero' | 'stringZero', S['NativeDecision']> = {
    numberZero: {
        decisionId: id(19),
        hostId: WORKFLOW_IDS.hostId,
        runId: id(20),
        // Candidate.3: Host internal sessions.session_id UUID, not provider native session text.
        hostSessionId: id(21),
        bindingGeneration: '2',
        nativeRef: 0,
        status: 'OPEN',
    },
    stringZero: {
        decisionId: id(19),
        hostId: WORKFLOW_IDS.hostId,
        runId: id(20),
        hostSessionId: id(21),
        bindingGeneration: '2',
        nativeRef: '0',
        status: 'OPEN',
    },
};

const acceptanceReceipt = (source: S['AcceptanceReceipt']['source']): S['AcceptanceReceipt'] => ({
    messageId: id(10),
    messageRevision: '1',
    taskId: WORKFLOW_IDS.taskId,
    attemptId: WORKFLOW_IDS.attemptId,
    contractRevision: '1',
    inputDigest: digest('a'),
    bindingGeneration: '2',
    receivedAt: '2026-11-07T00:00:00Z',
    source,
});

type DeliveryBase = Pick<S['Delivery'], 'queueItemId' | 'logicalMessageId' | 'messageId'
    | 'messageRevision' | 'queueRevision' | 'mailboxSeq' | 'dispatchId' | 'queueState'
    | 'requestedMode' | 'actualPath' | 'targetTurnId' | 'fallbackReason' | 'evidenceRef'
    | 'observedAt'>;

const deliveryBase: DeliveryBase = {
    queueItemId: id(13),
    logicalMessageId: id(14),
    messageId: id(10),
    messageRevision: '1',
    queueRevision: '1',
    mailboxSeq: '8',
    dispatchId: id(15),
    queueState: 'CLAIMED',
    // This is the queue steering preference, not the three acceptance modes.
    requestedMode: 'NEXT_SAFE_BOUNDARY',
    actualPath: 'NEXT_TURN',
    targetTurnId: id(16),
    fallbackReason: null,
    evidenceRef: 'evidence:15',
    observedAt: '2026-11-07T00:00:00Z',
};

export const deliveries: Record<'claimed' | 'sendStarted' | 'toolAck' | 'boundary' | 'restricted'
| 'unknown', S['Delivery']> = {
    claimed: {
        ...deliveryBase,
        dispatchPhase: 'CLAIMED',
        sendStartedAt: null,
        nativeEvidence: null,
        businessAcceptance: 'PENDING',
        acceptanceReceipt: null,
        acceptanceMode: 'TOOL_ACK',
    },
    sendStarted: {
        ...deliveryBase,
        dispatchPhase: 'SEND_STARTED',
        sendStartedAt: '2026-11-07T00:00:00Z',
        nativeEvidence: null,
        businessAcceptance: 'PENDING',
        acceptanceReceipt: null,
        acceptanceMode: 'TOOL_ACK',
    },
    toolAck: {
        ...deliveryBase,
        dispatchPhase: 'EVIDENCE_RECORDED',
        sendStartedAt: '2026-11-07T00:00:00Z',
        nativeEvidence: 'WRITTEN',
        businessAcceptance: 'ACCEPTED',
        acceptanceReceipt: acceptanceReceipt('TOOL_ACK'),
        acceptanceMode: 'TOOL_ACK',
    },
    boundary: {
        ...deliveryBase,
        dispatchPhase: 'EVIDENCE_RECORDED',
        sendStartedAt: '2026-11-07T00:00:00Z',
        nativeEvidence: 'WRITTEN',
        businessAcceptance: 'ACCEPTED',
        acceptanceReceipt: acceptanceReceipt('BOUNDARY_MANIFEST'),
        acceptanceMode: 'BOUNDARY_MANIFEST',
    },
    restricted: {
        ...deliveryBase,
        dispatchPhase: 'EVIDENCE_RECORDED',
        sendStartedAt: '2026-11-07T00:00:00Z',
        nativeEvidence: 'WRITTEN',
        businessAcceptance: 'ACCEPTED',
        acceptanceReceipt: acceptanceReceipt('RESTRICTED_RECEIVE_TURN'),
        acceptanceMode: 'RESTRICTED_TWO_TURN',
    },
    unknown: {
        ...deliveryBase,
        dispatchPhase: 'EVIDENCE_RECORDED',
        sendStartedAt: '2026-11-07T00:00:00Z',
        nativeEvidence: 'UNKNOWN',
        businessAcceptance: 'PENDING',
        acceptanceReceipt: null,
        acceptanceMode: 'TOOL_ACK',
    },
};

export const candidates: Record<'current' | 'previous', S['Candidate']> = {
    current: {
        resultId: WORKFLOW_IDS.resultId,
        candidateRevision: '5',
        taskId: WORKFLOW_IDS.taskId,
        attemptId: WORKFLOW_IDS.attemptId,
        executionContextId: WORKFLOW_IDS.executionContextId,
        manifestDigest: digest('7'),
        sourceRevision: 'abc123',
        environmentDigest: digest('a'),
        complete: true,
    },
    previous: {
        resultId: WORKFLOW_IDS.resultId,
        candidateRevision: '4',
        taskId: WORKFLOW_IDS.taskId,
        attemptId: WORKFLOW_IDS.attemptId,
        executionContextId: WORKFLOW_IDS.executionContextId,
        manifestDigest: digest('8'),
        sourceRevision: 'def456',
        environmentDigest: digest('b'),
        complete: true,
    },
};

const reviewCheck = (status: S['Check']['status']): S['Check'] => ({
    checkId: id(35),
    name: 'tests',
    required: true,
    status,
    evidenceRef: 'artifact:log',
    waiver: null,
});

export const reviews: Record<'current' | 'historical', S['Review']> = {
    // The current candidate r5 is still waiting for an independent review.
    current: {
        reviewTaskId: WORKFLOW_IDS.reviewTaskId,
        reviewAttemptId: WORKFLOW_IDS.reviewAttemptId,
        reviewTargetTaskId: WORKFLOW_IDS.taskId,
        resultId: WORKFLOW_IDS.resultId,
        candidateRevision: '5',
        acceptanceDigest: digest('a'),
        environmentDigest: digest('b'),
        reviewerBindingId: WORKFLOW_IDS.reviewerBindingId,
        checks: [],
        status: 'PENDING',
        acceptanceDisposition: null,
        executionCloseout: 'UNCONFIRMED',
        candidateIntegrity: 'UNKNOWN',
        reviewerIdentity: 'UNKNOWN',
    },
    // r4's PASS is history and must never be applied to r5.
    historical: {
        reviewTaskId: id(28),
        reviewAttemptId: WORKFLOW_IDS.reviewAttemptId,
        reviewTargetTaskId: WORKFLOW_IDS.taskId,
        resultId: WORKFLOW_IDS.resultId,
        candidateRevision: '4',
        acceptanceDigest: digest('a'),
        environmentDigest: digest('b'),
        reviewerBindingId: WORKFLOW_IDS.reviewerBindingId,
        checks: [reviewCheck('PASS')],
        status: 'ACCEPTED',
        acceptanceDisposition: 'PASSED',
        executionCloseout: 'CONFIRMED',
        candidateIntegrity: 'VERIFIED',
        reviewerIdentity: 'VERIFIED',
    },
};

const budgetBase: S['Budget'] = {
    goalLineageId: id(3),
    authorizationGrantId: id(4),
    budgetScopeId: id(5),
    defectLineageId: null,
    maxCalls: 10,
    maxAttempts: 5,
    usedAttempts: 1,
    usedCalls: 2,
    reservedCalls: 1,
    maxWallSeconds: 3600,
    maxTasks: 5,
    maxArtifactBytes: '1000000',
    maxContextTokens: null,
    maxCost: null,
    knownCost: null,
    currency: null,
    automaticReworkUsed: 0,
    automaticReworkLimit: 2,
    usedWallSeconds: null,
    reservedWallSeconds: null,
    reservedAttempts: 1,
    usedTasks: 1,
    reservedTasks: 0,
    usedArtifactBytes: null,
    reservedArtifactBytes: null,
    usedContextTokens: null,
    reservedContextTokens: null,
    reservedCost: null,
};

export const budgets: Record<'unknown' | 'reserved' | 'settled', S['Budget']> = {
    unknown: budgetBase,
    reserved: {
        ...budgetBase,
        usedWallSeconds: 120,
        reservedWallSeconds: 60,
        usedArtifactBytes: '128',
        reservedArtifactBytes: '64',
    },
    settled: {
        ...budgetBase,
        usedCalls: 3,
        reservedCalls: 0,
        usedWallSeconds: 120,
        reservedWallSeconds: 60,
        usedArtifactBytes: '192',
        reservedArtifactBytes: '0',
    },
};

export const capabilities: Record<'qualified' | 'unavailable', S['Capability']> = {
    qualified: {
        name: 'acceptance.tool_ack',
        featureEnabled: true,
        qualification: 'VERIFIED',
        available: true,
        reasonCodes: [],
        evidenceRefs: ['evidence:capability'],
    },
    unavailable: {
        name: 'acceptance.tool_ack',
        featureEnabled: false,
        qualification: 'UNVERIFIED',
        available: false,
        reasonCodes: ['CAPABILITY_UNVERIFIED'],
        evidenceRefs: [],
    },
};

export const allowedActions: Record<'enabled' | 'disabled', S['AllowedAction']> = {
    enabled: {action: 'READ_CANDIDATE', enabled: true, reasonCode: null,
        expectedEntityRevision: '1'},
    disabled: {action: 'POST_MESSAGE', enabled: false, reasonCode: 'CAPABILITY_UNVERIFIED',
        expectedEntityRevision: '1'},
};

export const conflictError: S['WorkflowError'] = {
    schemaVersion: 1,
    code: 'STATE_CONFLICT',
    reasonCode: 'VERSION_CONFLICT',
    message: 'Revision changed',
    currentEntityRevision: '2',
    currentFacts: {
        entityKind: 'WORKFLOW',
        entityId: WORKFLOW_IDS.workflowId,
        state: 'ACTIVE',
        entityRevision: '2',
        bindingGeneration: null,
    },
    allowedActions: [allowedActions.disabled],
    receiptUrl: null,
    retryable: false,
    requestId: 'req-1',
    runId: null,
};

export const cursorExpiredError: S['WorkflowError'] = {
    schemaVersion: 1,
    code: 'GONE',
    reasonCode: 'CURSOR_EXPIRED',
    message: 'Snapshot cursor expired',
    currentEntityRevision: null,
    currentFacts: null,
    allowedActions: [],
    receiptUrl: null,
    retryable: false,
    requestId: 'req-2',
    runId: null,
};

/** A new reasonCode must not become success or a guessed retry; the UI shows the server's own reason. */
export const unknownReasonError: S['WorkflowError'] = {
    schemaVersion: 1,
    code: 'STATE_CONFLICT',
    reasonCode: 'VENDOR_NEW_REASON',
    message: 'Server explains a new condition',
    currentEntityRevision: null,
    currentFacts: null,
    allowedActions: [],
    receiptUrl: null,
    retryable: false,
    requestId: 'req-3',
    runId: null,
};

export const pageEntityTooLargeError: S['WorkflowError'] = {
    schemaVersion: 1,
    code: 'STATE_CONFLICT',
    reasonCode: 'PAGE_ENTITY_TOO_LARGE',
    message: 'Entity cannot fit in one page',
    currentEntityRevision: null,
    currentFacts: null,
    allowedActions: [],
    receiptUrl: null,
    retryable: false,
    requestId: null,
    runId: null,
};

/** Raw transport fixtures: only strings/statuses, never typed as a successful business object. */
export const corruptReceiptText = `{"schemaVersion":1,"commandId":"${id(1)}","status":"PERSISTED"`;
export const proxyFailureBodies = Object.freeze({
    html502: '<html><body>bad gateway</body></html>',
    json504: '{"code":"GATEWAY_TIMEOUT","message":"upstream timed out"}',
});

/** Invalid fixtures, kept as plain JSON so the schema test is the only thing that can accept them. */
export const invalidFixtures: Record<string, unknown> = {
    missingCommandId: (() => {
        const copy: Record<string, unknown> = structuredClone(createCommand);
        delete copy.commandId;
        return copy;
    })(),
    numericExpectedRevision: {...structuredClone(createCommand), expectedEntityRevision: 0},
    unknownCommandType: {...structuredClone(createCommand), type: 'NOT_A_COMMAND'},
    unknownCommandVersion: {...structuredClone(createCommand), schemaVersion: 2},
    missingReceiptStatus: (() => {
        const copy: Record<string, unknown> = structuredClone(receipt);
        delete copy.status;
        return copy;
    })(),
    numericWorkflowSeq: {...structuredClone(receipt), workflowSeq: 9007199254740993},
    unknownEventType: {...structuredClone(workflowEvent), type: 'SOMETHING_ELSE'},
    unknownEventVersion: {...structuredClone(workflowEvent), schemaVersion: 2},
    numericEventSeq: {...structuredClone(workflowEvent), workflowSeq: 9007199254740994},
    acceptedDeliveryWithoutReceipt: (() => {
        const copy: Record<string, unknown> = structuredClone(deliveries.boundary);
        delete copy.acceptanceReceipt;
        return copy;
    })(),
    incompleteSnapshotWithCursor: {...structuredClone(snapshotPage1), complete: false, nextCursor: null},
    wrongDeliverySource: (() => {
        const copy: S['Delivery'] = structuredClone(deliveries.boundary);
        copy.acceptanceReceipt = {...acceptanceReceipt('TOOL_ACK')};
        return copy;
    })(),
    acceptedBeforeSend: {
        ...structuredClone(deliveries.claimed),
        businessAcceptance: 'ACCEPTED',
        acceptanceReceipt: acceptanceReceipt('TOOL_ACK'),
    },
    sendMarkerWithoutTime: {
        ...structuredClone(deliveries.claimed),
        dispatchPhase: 'SEND_STARTED',
        sendStartedAt: null,
    },
    reviewFailedPass: {
        ...structuredClone(reviews.historical),
        checks: [{...reviewCheck('FAIL')}],
        acceptanceDisposition: 'PASSED',
    },
    reviewUnwaivedException: {
        ...structuredClone(reviews.historical),
        checks: [{...reviewCheck('FAIL')}],
        acceptanceDisposition: 'WITH_EXCEPTIONS',
    },
    reviewNotRunStatus: {
        ...structuredClone(reviews.historical),
        checks: [{checkId: id(35), name: 'tests', required: true, status: 'NOT_RUN',
            evidenceRef: 'artifact:log', waiver: null}],
    },
    reviewUnclosed: {
        ...structuredClone(reviews.historical),
        executionCloseout: 'UNCONFIRMED',
    },
    disabledActionWithoutReason: {
        action: 'POST_MESSAGE',
        enabled: false,
        reasonCode: null,
        expectedEntityRevision: '1',
    },
    capabilityAvailableUnverified: {
        name: 'acceptance.tool_ack',
        featureEnabled: false,
        qualification: 'UNVERIFIED',
        available: true,
        reasonCodes: ['CAPABILITY_UNVERIFIED'],
        evidenceRefs: [],
    },
    eventsQueryBoth: {afterSeq: '3', cursor: 'opaque'},
    eventsQueryNeither: {},
    oldNativeSessionField: {
        ...structuredClone(nativeDecisions.numberZero),
        sessionId: id(21),
        hostSessionId: undefined,
    },
};
