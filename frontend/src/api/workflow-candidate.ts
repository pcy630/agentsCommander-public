import type {components} from './generated/contracts';
import {download, HttpError, request} from './http-client.mjs';
import {isWorkflowSchemaValid} from './workflow-runtime-validator.mjs';
import {canonicalWorkflowJson, isWorkflowSeq, sha256Hex, type WorkflowScope} from './workflow';

type Schemas = components['schemas'];
export type Candidate = Schemas['Candidate'];
export type ArtifactManifest = Schemas['ArtifactManifest'];
export type CandidateDiff = Schemas['CandidateDiff'];
export type WorkflowQaAssignment = Schemas['WorkflowQaAssignment'];

function candidateResourcePath(scope: WorkflowScope, candidate: Candidate, resource: 'manifest' | 'diff' | 'download' | 'qa') {
    const {projectId, workflowId} = scope;
    const {resultId, candidateRevision} = candidate;
    if (!isWorkflowSeq(candidateRevision)) throw new TypeError('Invalid candidate revision');
    return '/api/projects/' + encodeURIComponent(projectId) + '/workflows/' + encodeURIComponent(workflowId)
        + '/candidates/' + encodeURIComponent(resultId) + '/revisions/' + candidateRevision + '/' + resource;
}

function matchesCandidate(candidate: Candidate, value: ArtifactManifest | CandidateDiff | WorkflowQaAssignment) {
    return value.resultId === candidate.resultId && value.candidateRevision === candidate.candidateRevision
        && value.manifestDigest === candidate.manifestDigest;
}

export async function readCandidateManifest(scope: WorkflowScope, candidate: Candidate, signal: AbortSignal) {
    const value = await request<ArtifactManifest>(candidateResourcePath(scope, candidate, 'manifest'), undefined, undefined, signal);
    if (!isWorkflowSchemaValid('ArtifactManifest', value) || !matchesCandidate(candidate, value)
        || value.executionContextId !== candidate.executionContextId || value.sourceRevision !== candidate.sourceRevision
        || value.environmentDigest !== candidate.environmentDigest || value.complete !== candidate.complete) {
        throw new HttpError(200, 'INVALID_RESPONSE');
    }
    const {manifestDigest, ...content} = value;
    if (manifestDigest !== `sha256:${sha256Hex(canonicalWorkflowJson(content))}`) {
        throw new HttpError(200, 'INVALID_RESPONSE');
    }
    return value;
}

export async function readCandidateDiff(scope: WorkflowScope, candidate: Candidate, signal: AbortSignal) {
    const value = await request<CandidateDiff>(candidateResourcePath(scope, candidate, 'diff'), undefined, undefined, signal);
    if (!isWorkflowSchemaValid('CandidateDiff', value) || !matchesCandidate(candidate, value)) {
        throw new HttpError(200, 'INVALID_RESPONSE');
    }
    return value;
}

export async function downloadCandidate(scope: WorkflowScope, candidate: Candidate, signal: AbortSignal) {
    const {blob} = await download(candidateResourcePath(scope, candidate, 'download'), undefined, signal);
    if (!blob.size) throw new HttpError(200, 'INVALID_RESPONSE');
    return blob;
}

export async function readCandidateQa(scope: WorkflowScope, candidate: Candidate, signal: AbortSignal) {
    const value = await request<WorkflowQaAssignment>(candidateResourcePath(scope, candidate, 'qa'), undefined, undefined, signal);
    if (!isWorkflowSchemaValid('WorkflowQaAssignment', value) || !matchesCandidate(candidate, value)
        || value.projectId !== scope.projectId || value.workflowId !== scope.workflowId
        || value.reviewTargetTaskId !== candidate.taskId || value.acceptedAssignment.taskId !== value.reviewTaskId
        || value.acceptedAssignment.attemptId !== value.reviewAttemptId
        || value.acceptedAssignment.inputDigest !== candidate.manifestDigest
        || value.acceptedAssignment.bindingGeneration !== value.bindingGeneration) {
        throw new HttpError(200, 'INVALID_RESPONSE');
    }
    if (value.review && (value.review.resultId !== candidate.resultId
        || value.review.candidateRevision !== candidate.candidateRevision
        || value.review.reviewTargetTaskId !== value.reviewTargetTaskId
        || value.review.reviewTaskId !== value.reviewTaskId || value.review.reviewAttemptId !== value.reviewAttemptId
        || value.review.reviewerBindingId !== value.reviewerBindingId
        || value.review.acceptanceDigest !== value.acceptanceDigest
        || value.review.environmentDigest !== value.environmentDigest)) {
        throw new HttpError(200, 'INVALID_RESPONSE');
    }
    return value;
}
