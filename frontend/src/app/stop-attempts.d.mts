/** 一次停止尝试的本地身份。 */
export type StopRecord = {attempt: number};
/** `runId → 本次尝试`；run 还没停下或回执未知时它一直在。 */
export type StopRecords = Record<string, StopRecord>;

/** 登记一次停止请求（同步，先于网络）。 */
export declare function recordStop(records: StopRecords | null | undefined, runId: string, attempt: number): StopRecords;
/** 撤回一次已被证明未受理的尝试；只删同一身份，不碰别的 run。 */
export declare function refuseStop(records: StopRecords | null | undefined, runId: string, attempt: number): StopRecords;
/** 只回收权威快照里已 `ENDED` 的 run；没变化时返回原对象。 */
export declare function releaseEnded(records: StopRecords | null | undefined, runs: readonly {runId: string; state: string}[] | null | undefined): StopRecords;
/** 仍然受本地停止事实约束的 run。 */
export declare function lockedRuns(records: StopRecords | null | undefined): string[];
/** 401/403（controller 之前拒绝）才证明这次请求没有被受理。 */
export declare function unacceptedStop(cause: unknown): boolean;
