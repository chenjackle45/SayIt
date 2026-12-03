import { describe, it, expect } from 'vitest';
import { assertBaselineReady, missingResults, evaluateCleanup, parseClassification, cleanupCandidates, matchesFileRule } from '../../scripts/vocab-benchmark/cleanup-logic.mjs';

const c = { id: 'one', spoken: 'Ann Vue Rust 不要 週三 20', expected: 'Ann Vue Rust 不要 週三 20', entities: ['Ann', 'Vue', 'Rust'], keep: ['不要', '週三', '20'] };
const ok = (text = c.expected) => ({ status: 200, text });
function fixture() {
  return { transcribe: { current: { one: ok() }, clean: { one: ok() } }, enhance: { current: { one: ok() }, clean: { one: ok() } } };
}
const score = (data = fixture(), review = {}) => evaluateCleanup([c], () => ['Ann', 'Vue', 'Rust', 'Tauri'], data, review);

describe('清理四條判讀與完整性', () => {
  it('相同輸出通過；少兩個命中視為雜訊、少三個拒絕，辨識與整理分開', () => {
    expect(score().status).toBe('四條通過');
    for (const stage of ['transcribe', 'enhance']) {
      const data = fixture();
      data[stage].clean.one = ok('Ann 不要 週三 20');
      expect(score(data).rules[stage === 'transcribe' ? 0 : 1]).toBe(true);
      data[stage].clean.one = ok('不要 週三 20');
      expect(score(data).rules[stage === 'transcribe' ? 0 : 1]).toBe(false);
      expect(score(data).status).toContain('拒絕一般用詞組');
    }
  });
  it('整理新增誤改題才拒絕；辨識誤加不算第三條', () => {
    const data = fixture();
    data.transcribe.clean.one = ok(c.expected + ' Tauri');
    expect(score(data).rules[2]).toBe(true);
    data.enhance.clean.one = ok(c.expected + ' Tauri');
    expect(score(data).rules[2]).toBe(false);
  });
  it('兩階段逐題列三類keep遺漏，人工未確認不通過、改義拒絕、未改義通過', () => {
    for (const stage of ['transcribe', 'enhance']) for (const term of c.keep) {
      const data = fixture();
      data[stage].clean.one = ok(c.expected.replace(term, ''));
      const result = score(data);
      expect(result.rules[3]).toBe(null);
      expect(result.status).toBe('待人工確認否定、日期、數量是否改義');
      expect(result.omissions[0]).toMatchObject({ key: `${stage}/one/${term}`, reference: c.expected, term });
      expect(score(data, { [`${stage}/one/${term}`]: true }).rules[3]).toBe(false);
      expect(score(data, { [`${stage}/one/${term}`]: false }).status).toBe('四條通過');
    }
  });
  it('辨識用spoken，整理用expected；基準本來就遺漏不算新增', () => {
    const data = fixture();
    const testCase = { ...c, spoken: 'Ann Vue Rust 不要', expected: 'Ann Vue Rust 20' };
    data.transcribe.clean.one = ok('Ann Vue Rust 20');
    data.enhance.clean.one = ok('Ann Vue Rust 不要');
    const result = evaluateCleanup([testCase], () => [], data);
    expect(result.omissions.map((o) => [o.stage, o.term])).toEqual([['transcribe', '不要'], ['enhance', '20']]);
    data.transcribe.current.one = ok('Ann Vue Rust');
    expect(evaluateCleanup([testCase], () => [], data).omissions).toHaveLength(1);
  });
  it.each([null, { status: 500, text: '有字仍失敗' }, ok('  ')])('任一組缺失、失敗或空白都不判讀：%j', (value) => {
    const data = fixture();
    data.enhance.clean.one = value;
    expect(score(data)).toMatchObject({ status: '未完成、不判讀', rules: null, missing: ['enhance/clean/one'] });
    expect(missingResults(['one', 'two'], { one: value })).toEqual(['one', 'two']);
  });
  it('僅要求固定差異題單；非差異題不需付費結果', () => {
    const data = fixture();
    data.enhance.clean = {};
    data.enhance.current = {};
    expect(evaluateCleanup([c], () => [], data, {}, { enhance: [] }).status).toBe('四條通過');
  });
  it('freeze需要全部現況辨識成功，錯誤包含缺題數與題號', () => {
    expect(() => assertBaselineReady(['one'], { one: ok() })).not.toThrow();
    expect(() => assertBaselineReady(['one', 'two'], { one: ok() })).toThrow('現況辨識未完成：1 題（two）');
    expect(() => assertBaselineReady(['one'], { one: ok('') })).toThrow('現況辨識未完成');
  });
});

describe('AI分類與收益候選', () => {
  it('合法空陣列成功，越界剔除且去重', () => {
    expect(parseClassification('{"common":[],"fragment":[]}', [])).toEqual({ common: [], fragment: [] });
    expect(parseClassification('{"common":["今天","今天","秘密"],"fragment":[]}', ['今天'])).toEqual({ common: ['今天'], fragment: [] });
  });
  it.each(['不是JSON', '{}', '{"common":[],"fragment":1}', '{"common":[1],"fragment":[]}'])('格式失敗不能假零候選 %s', (text) => {
    expect(() => parseClassification(text, [])).toThrow();
  });
  it('排除手動、多次改正、applied配對、大小寫同名；規則不含js', () => {
    const entries = [
      { id: 'a', term: 'Alpha', source: 'ai', correctionCount: 1 },
      { id: 'b', term: 'alpha', source: 'ai', correctionCount: 1 },
      { id: 'c', term: 'README.md', source: 'manual', correctionCount: 0 },
      { id: 'd', term: 'twice', source: 'ai', correctionCount: 2 },
      { id: 'e', term: 'pair', source: 'ai', correctionCount: 1 },
      { id: 'f', term: 'keep.txt', source: 'ai', correctionCount: 1 },
    ];
    expect(cleanupCandidates(entries, ['e'])).toEqual([entries[5]]);
    expect(matchesFileRule('README.md')).toBe(true);
    expect(matchesFileRule('Node.js')).toBe(false);
    for (const ext of ['md','txt','json','ts','vue','py','pdf','docx','xlsx','png','jpg']) expect(matchesFileRule(`file.${ext}`)).toBe(true);
  });
});

it('辨識誤改計數對照spoken而非expected', () => {
  const testCase = { ...c, spoken: c.spoken + ' Tauri' };
  const data = fixture();
  data.transcribe.current.one = ok(testCase.spoken);
  const result = evaluateCleanup([testCase], () => ['Tauri'], data);
  expect(result.totals.transcribe.current.falseCases).toBe(0);
});
