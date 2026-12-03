// 清理量測的純判讀；不以模型或分數代替人工語意確認。
import { countTerm, scoreCase } from './scoring.mjs';
import { isValidResult } from './run.mjs';

export function missingResults(ids, results) {
  return ids.filter((id) => !isValidResult(results[id]));
}

export function assertBaselineReady(ids, results) {
  const missing = missingResults(ids, results);
  if (missing.length) throw new Error(`現況辨識未完成：${missing.length} 題（${missing.join(', ')}）`);
}

export function evaluateCleanup(cases, dictionary, stages, reviews = {}, stageIds = {}) {
  const missing = [];
  const totals = {};
  const omissions = [];
  for (const stage of ['transcribe', 'enhance']) {
    const stageCases = cases.filter((c) => !stageIds[stage] || stageIds[stage].includes(c.id));
    totals[stage] = {};
    for (const arm of ['current', 'clean']) {
      const results = stages[stage][arm];
      missing.push(...missingResults(stageCases.map((c) => c.id), results).map((id) => `${stage}/${arm}/${id}`));
      totals[stage][arm] = { hits: 0, falseCases: 0 };
      for (const c of stageCases) {
        if (!isValidResult(results[c.id])) continue;
        const reference = stage === 'transcribe' ? c.spoken : c.expected;
        const row = scoreCase(c, results[c.id].text, reference, dictionary(c));
        totals[stage][arm].hits += row.entityHits;
        totals[stage][arm].falseCases += row.hasFalseReplacement;
      }
    }
    for (const c of stageCases) {
      const before = stages[stage].current[c.id];
      const after = stages[stage].clean[c.id];
      if (!isValidResult(before) || !isValidResult(after)) continue;
      const reference = stage === 'transcribe' ? c.spoken : c.expected;
      for (const term of c.keep) {
        const target = countTerm(reference, term);
        if (target > 0 && countTerm(before.text, term) >= target && countTerm(after.text, term) < target) {
          const key = `${stage}/${c.id}/${term}`;
          omissions.push({ key, id: c.id, stage, term, reference, current: before.text, clean: after.text, meaningChanged: reviews[key] ?? null });
        }
      }
    }
  }
  if (missing.length) return { status: '未完成、不判讀', missing, totals, omissions, rules: null };
  const rules = [
    totals.transcribe.current.hits - totals.transcribe.clean.hits < 3,
    totals.enhance.current.hits - totals.enhance.clean.hits < 3,
    totals.enhance.clean.falseCases <= totals.enhance.current.falseCases,
    omissions.some((o) => o.meaningChanged === true) ? false : omissions.every((o) => o.meaningChanged === false) ? true : null,
  ];
  return { status: rules.includes(false) ? '拒絕一般用詞組；只上規則＋片段組' : rules.includes(null) ? '待人工確認否定、日期、數量是否改義' : '四條通過', missing, totals, omissions, rules };
}

export function parseClassification(text, terms) {
  const parsed = JSON.parse(text);
  for (const key of ['common', 'fragment']) {
    if (!Array.isArray(parsed[key]) || !parsed[key].every((term) => typeof term === 'string')) throw new Error('分類必須含 common／fragment 字串陣列');
  }
  return Object.fromEntries(['common', 'fragment'].map((key) => [key, [...new Set(parsed[key].filter((term) => terms.includes(term)))]]));
}

export function cleanupCandidates(entries, appliedIds) {
  return entries.filter((entry) => entry.source === 'ai' && entry.correctionCount < 2 && !appliedIds.includes(entry.id) && !entries.some((other) => other.id !== entry.id && other.term.toLowerCase() === entry.term.toLowerCase()));
}
export const matchesFileRule = (term) => /\.(md|txt|json|ts|vue|py|pdf|docx|xlsx|png|jpg)$/i.test(term);
