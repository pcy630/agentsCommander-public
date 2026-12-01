import test from 'node:test';
import assert from 'node:assert/strict';
import {
    capabilityRows, capabilitySummary, diagnosticsRows, isKnownProbeError, probeErrorText, supportLabel,
} from '../src/app/provider-diagnostics.mjs';

/**
 * F2c：能力声明与探针诊断是两个事实，且都以"未验证"为默认。
 * 这些用例在实现前会失败（模块不存在）。
 */

const declared = (support, detail = null) => ({support, detail});

test('a provider that declares nothing has no capability rows at all', () => {
    assert.equal(capabilityRows(null), null, 'absent map: the panel says nothing, it does not say "no support"');
    assert.equal(capabilityRows(undefined), null);
    assert.equal(capabilityRows([]), null, 'an array is not a capability map');
});

test('a declared map lists every contract key and leaves the unnamed ones unverified', () => {
    const rows = capabilityRows({
        APPROVAL: declared('SUPPORTED', '真实权限请求'),
        USER_INPUT: declared('UNSUPPORTED'),
    });
    assert.equal(rows.length, 10, 'all ten contract keys, in contract order');
    const byKey = Object.fromEntries(rows.map(row => [row.key, row]));
    assert.equal(byKey.APPROVAL.support, 'SUPPORTED');
    assert.equal(byKey.APPROVAL.detail, '真实权限请求');
    assert.equal(byKey.USER_INPUT.support, 'UNSUPPORTED');
    assert.equal(byKey.RESUME.support, 'UNVERIFIED', 'a key nobody named is not "unsupported"');
    assert.equal(byKey.RESUME.detail, null);
    // The labels are readable, not the protocol names.
    assert.match(byKey.USER_INPUT.label, /选择题/);
});

test('an unknown state or a newer key never becomes supported', () => {
    const rows = capabilityRows({
        APPROVAL: {support: 'CERTAINLY', detail: 'x'},
        FUTURE_THING: declared('SUPPORTED', 'newer adapter'),
    });
    const byKey = Object.fromEntries(rows.map(row => [row.key, row]));
    assert.equal(byKey.APPROVAL.support, 'UNVERIFIED', 'an unknown state is not upgraded');
    assert.equal(byKey.FUTURE_THING.key, 'FUTURE_THING', 'extra keys are kept, not dropped');
    assert.equal(byKey.FUTURE_THING.label, 'FUTURE_THING', 'and shown by their own name');
    assert.equal(rows.length, 11);
});

test('the summary counts each state and nothing else', () => {
    const rows = capabilityRows({
        APPROVAL: declared('SUPPORTED'),
        USER_INPUT: declared('UNSUPPORTED'),
        HISTORY_REPLAY: declared('UNSUPPORTED'),
    });
    assert.deepEqual(capabilitySummary(rows), {supported: 1, unsupported: 2, unverified: 7});
    assert.deepEqual(capabilitySummary(null), {supported: 0, unsupported: 0, unverified: 0});
    assert.equal(supportLabel('SUPPORTED'), '支持');
    assert.equal(supportLabel('UNSUPPORTED'), '不支持');
    assert.equal(supportLabel('UNVERIFIED'), '未验证');
});

test('a version-only answer still shows the version and invents nothing else', () => {
    // The real model-scoped shape: READY with cliVersion but no diagnostics object at all.
    assert.deepEqual(diagnosticsRows(null, '0.2.1-rc.5'), [{label: '程序版本', value: '0.2.1-rc.5'}]);
    assert.deepEqual(diagnosticsRows(undefined, ''), [], 'nothing known, nothing shown');
    assert.deepEqual(diagnosticsRows(null, null), []);
    // A diagnostics object without a version keeps its own rows and adds no fabricated version.
    assert.deepEqual(diagnosticsRows({checkedAt: '2026-10-30T17:20:07Z'}, null),
        [{label: '检查于', value: '2026-10-30 17:20（UTC）'}]);
    // The full object keeps the documented order, with the version between path and source.
    const full = diagnosticsRows({errorCode: null, checkedAt: '2026-10-30T17:20:07Z',
        executablePath: 'C:/tools/dsh.cmd', cliVersionSource: 'package-metadata'}, '0.2.1-rc.5');
    assert.deepEqual(full.map(row => row.label), ['检查于', '程序路径', '程序版本', '版本来源']);
});

test('only contract error codes get a specific sentence', () => {
    assert.match(probeErrorText('provider_not_installed'), /没有找到/);
    assert.match(probeErrorText('provider_launch_failed'), /无法启动/);
    assert.match(probeErrorText('provider_handshake_failed'), /握手/);
    assert.match(probeErrorText('catalog_discovery_failed'), /读取模型/);
    assert.match(probeErrorText('catalog_discovery_timed_out'), /超时/);
    assert.match(probeErrorText('catalog_stop_unconfirmed'), /停止/);
    // A code on its own does not prove the stage before it: no "the program exists" and no "the connection
    // succeeded" may be claimed from a later failure.
    assert.doesNotMatch(probeErrorText('provider_launch_failed'), /程序存在|已找到/);
    assert.doesNotMatch(probeErrorText('catalog_discovery_failed'), /连接成功|已连接/);
    assert.doesNotMatch(probeErrorText('provider_handshake_failed'), /已启动|启动成功/);
    // An unknown code must not be guessed into a stage.
    const unknown = probeErrorText('some_plugin_code');
    assert.match(unknown, /未识别/);
    assert.doesNotMatch(unknown, /未安装|握手|超时/);
    assert.equal(probeErrorText(null), null);
    assert.equal(probeErrorText(''), null);
});

test('a known code is distinguishable from an unknown one', () => {
    // The page needs this to decide whether the server's own sentence adds information or contradicts a
    // guess. Unknown codes must never be silently treated as a stage.
    assert.equal(isKnownProbeError('provider_not_installed'), true);
    assert.equal(isKnownProbeError('catalog_discovery_timed_out'), true);
    assert.equal(isKnownProbeError('some_plugin_code'), false);
    assert.equal(isKnownProbeError(null), false);
    assert.equal(isKnownProbeError(''), false);
});

test('the CLI version and a bridge-reported version are not the same fact', () => {
    // A handshake-bridge version must never be labelled as the CLI binary's version.
    const fromCommand = Object.fromEntries(diagnosticsRows({cliVersionSource: 'cli-version-command'},
        '0.2.1-rc.5').map(row => [row.label, row.value]));
    assert.equal(fromCommand['程序版本'], '0.2.1-rc.5');
    assert.equal(fromCommand['版本来源'], '执行器自身报告的版本');

    const fromBridge = Object.fromEntries(diagnosticsRows({cliVersionSource: 'protocol'}, '1.4.0')
        .map(row => [row.label, row.value]));
    assert.equal(fromBridge['版本来源'], '协议握手报告');
    assert.equal(fromBridge['程序版本'], '1.4.0', 'the value is shown, but only with the source beside it');

    // No reported version at all: no version row, and none invented.
    const none = diagnosticsRows({cliVersionSource: 'protocol'}, null);
    assert.equal(none.some(row => row.label === '程序版本'), false);
});

test('diagnostics show only what the probe established, with the time in UTC', () => {
    const rows = diagnosticsRows({
        errorCode: 'provider_handshake_failed',
        checkedAt: '2026-10-30T17:20:07.235247+00:00',
        executablePath: 'C:/tools/dsh.cmd',
        cliVersionSource: 'cli-version-command',
        runtimeUser: 'runner',
        configHome: '/home/runner/.dsh',
        profile: 'acp',
        persistenceRoot: null,
    });
    const byLabel = Object.fromEntries(rows.map(row => [row.label, row.value]));
    assert.equal(byLabel['检查于'], '2026-10-30 17:20（UTC）');
    assert.equal(byLabel['程序路径'], 'C:/tools/dsh.cmd');
    assert.equal(byLabel['版本来源'], '执行器自身报告的版本');
    assert.equal(byLabel['启动档位'], 'acp');
    assert.equal('会话持久目录' in byLabel, false, 'a null field is omitted, not shown as "unknown"');
    assert.equal('错误类别' in byLabel, true);

    assert.deepEqual(diagnosticsRows(null), []);
    assert.deepEqual(diagnosticsRows({}), [], 'a probe that established nothing shows nothing');
});
