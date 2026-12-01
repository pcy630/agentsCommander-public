/** Actionable guidance only for the diagnosed container execution gate. */
export function executionAdmissionMessage(code) {
    return code === 'EXECUTION_ADMISSION_BLOCKED'
        ? '执行门禁当前关闭，模型清单无法刷新。请检查部署登记和维护状态，完成恢复后刷新清单再发送。'
        : null;
}

export function catalogAdmissionMessage(catalog) {
    return catalog?.state === 'FAILED' && catalog?.error === 'execution_admission_blocked'
        ? executionAdmissionMessage('EXECUTION_ADMISSION_BLOCKED') : null;
}
