// @vitest-environment node
import { expect, it } from 'vitest';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync, spawnSync } from 'node:child_process';
import { evaluateCleanupModel, redactCleanupSecrets } from '../../scripts/vocab-benchmark/cleanup-models.mjs';
const labels = [1,2,3,4].map(i=>({term:`片${i}`,label:'fragment'})).concat([{term:'留',label:'keep'},{term:'常',label:'common'}]);
it('門檻每條獨立阻塞，common 誤判另列；重複不重計',()=>{
 const score=(terms=['片1','片2','片3'],founder: string[]=[],format=0,request=0)=>evaluateCleanupModel(labels,terms,founder,format,request);
 expect(score()).toMatchObject({passed:true,hits:3});
 expect(score(['片1','片2','片3','片4'])).toMatchObject({passed:true,hits:4});
 expect(score(['片1','片2','片2'])).toMatchObject({passed:false,hits:2});
 expect(score(undefined,[],1).passed).toBe(false);
 expect(score(undefined,[],0,1).passed).toBe(false);
 expect(score(undefined,['專名']).passed).toBe(false);
 expect(score(['片1','片2','片3','留'])).toMatchObject({passed:false,keepFalse:['留']});
 expect(score(['片1','片2','片3','常'])).toMatchObject({passed:true,commonFalse:['常']});
});
it('去除每個金鑰、重複與 JSON 跳脫形式',()=>{
 expect(redactCleanupSecrets('abc abc def', ['abc','def'])).toBe('*** *** ***');
 expect(redactCleanupSecrets(JSON.stringify({text:'ab"c'})+' ab"c',['ab"c'])).toBe('{"text":"***"} ***');
});
it('CLI 正式載入、唯讀副本、所有模型、原始回應與失敗統計；dry-run 零網路',()=>{
 const dir=fs.mkdtempSync(path.join(os.tmpdir(),'cleanup-models-'));
 try {
  const db=path.join(dir,'fixture.db');
  execFileSync('sqlite3',[db,"CREATE TABLE vocabulary (id TEXT,term TEXT,source TEXT,correction_count INTEGER); CREATE TABLE vocabulary_replacements (vocabulary_id TEXT,status TEXT); INSERT INTO vocabulary VALUES ('1','合成專名','ai',1),('2','手動','manual',1),('3','test.md','ai',1);"]);
  execFileSync('sqlite3',[db,"WITH RECURSIVE n(x) AS (VALUES(2) UNION ALL SELECT x+1 FROM n WHERE x<101) INSERT INTO vocabulary SELECT 'n'||x, '測試專名'||x, 'ai', 1 FROM n;"]);
  execFileSync('sqlite3',[db,"INSERT INTO vocabulary VALUES ('x1','排除多次','ai',2),('x2','排除配對','ai',1),('x3','排除同名','ai',1),('x4','排除同名','manual',1); INSERT INTO vocabulary_replacements VALUES ('x2','applied');"]);
  const readonly=spawnSync('sqlite3',[`file:${db}?immutable=1`,"INSERT INTO vocabulary VALUES ('bad','不得寫入','ai',1)"],{encoding:'utf8'});
  expect(readonly.status).not.toBe(0);expect(readonly.stderr).toContain('readonly');
  const preload=path.join(dir,'fetch.mjs');
  fs.writeFileSync(preload,`let calls=0; globalThis.fetch=async (url,init)=>{calls++; if(process.env.FAIL_NETWORK) throw new Error('意外網路'); const b=JSON.parse(init.body); if((b.generationConfig?.maxOutputTokens ?? b.max_completion_tokens ?? b.max_tokens)!==8192) throw new Error('tokens'); const prompt=b.system_instruction?.parts[0].text ?? b.system ?? b.messages[0].content; if(!prompt.includes('不確定就不要列')) throw new Error('prompt'); const terms=JSON.parse(b.messages?.at(-1).content ?? b.contents.at(-1).parts[0].text); if(terms.length>100 || terms.includes('手動') || terms.includes('test.md') || terms.some(t=>t.startsWith('排除'))) throw new Error('候選或分批錯誤'); if(process.env.CASE==='error') throw new Error('offline test-key'); if(process.env.CASE==='http') return new Response('test-key',{status:429}); if(process.env.CASE==='invalid') return Response.json({choices:[{message:{content:'test-key'}}]}); const content=JSON.stringify({common:[],fragment:process.env.CASE==='fragments'?(terms.includes('合成專名')?['合成專名']:terms.filter(t=>['Teleg','幫我把這個','然後那個是'].includes(t))):[]}); return Response.json(url.includes('googleapis')?{candidates:[{content:{parts:[{text:content}]}}]}:url.includes('anthropic')?{content:[{type:'text',text:content}]}:{choices:[{message:{content}}],echo:'test-key',echoTerm:terms[0]});};`);
  const labelSet=path.join(dir,'label-set.json');
  fs.writeFileSync(labelSet,JSON.stringify({labels:[{term:'inside',label:'common'},{term:'Teleg',label:'fragment'},{term:'幫我把這個',label:'fragment'},{term:'然後那個是',label:'fragment'},{term:'Anthrop',label:'fragment'},{term:'合成品牌',label:'keep'}]}));
  const env={...process.env,CLEANUP_LABEL_SET:labelSet,CLEANUP_MODELS_OUT:path.join(dir,'out'),CLEANUP_VOCAB_DB:`file:${db}?immutable=1`,SAYIT_KEY_GROQ:'test-key',SAYIT_KEY_GEMINI:'',SAYIT_KEY_OPENAI:'',SAYIT_KEY_ANTHROPIC:''};
  const run=(args: string[]=[],extra={})=>spawnSync(process.execPath,['--import',preload,'scripts/vocab-benchmark/cleanup-models.mjs',...args],{env:{...env,...extra},encoding:'utf8'});
  let result=run(['--dry-run'],{FAIL_NETWORK:'1'});
  expect(result.status,result.stderr).toBe(0);expect(result.stdout).toContain('實際呼叫 0 次');expect(result.stdout).toContain('備妥全部金鑰後 27 次');expect(result.stdout).toContain('未測：沒有金鑰');expect(fs.existsSync(env.CLEANUP_MODELS_OUT)).toBe(false);
  result=run();expect(result.status,result.stderr).toBe(0);
  let summary=JSON.parse(fs.readFileSync(path.join(env.CLEANUP_MODELS_OUT,'summary.json'),'utf8'));
  expect(summary.calls).toBe(9);expect(summary.results).toHaveLength(9);expect(summary.results[0]).toMatchObject({formatFailures:0,requestFailures:0,hits:0,passed:false});
  const raw=fs.readFileSync(path.join(env.CLEANUP_MODELS_OUT,'qwen_qwen3.8-27b/1-label.raw.txt'),'utf8');expect(raw).toContain('choices');expect(raw).toContain('common');expect(raw).toContain('***');expect(raw).not.toContain('test-key');expect(JSON.parse(raw).echoTerm).toBe('inside');
  for(const [mode,format,request] of [['invalid',3,0],['error',0,3],['http',0,3]] as const){
   result=run([],{CASE:mode});expect(result.status,result.stderr).toBe(0);
   summary=JSON.parse(fs.readFileSync(path.join(env.CLEANUP_MODELS_OUT,'summary.json'),'utf8'));
   expect(summary.results[0]).toMatchObject({formatFailures:format,requestFailures:request,passed:false});
   if(mode!=='invalid') {const err=fs.readFileSync(path.join(env.CLEANUP_MODELS_OUT,'qwen_qwen3.8-27b/1-label.error.txt'),'utf8');expect(err).not.toContain('test-key');expect(err).toMatch(/offline|rateLimited/);}
  }
  result=run([],{SAYIT_KEY_GEMINI:'test-key',SAYIT_KEY_OPENAI:'test-key',SAYIT_KEY_ANTHROPIC:'test-key'});
  expect(result.status,result.stderr).toBe(0);
  summary=JSON.parse(fs.readFileSync(path.join(env.CLEANUP_MODELS_OUT,'summary.json'),'utf8'));
  expect(summary.calls).toBe(27);expect(summary.results.every(row=>row.formatFailures===0 && row.requestFailures===0)).toBe(true);
  const resultFile=JSON.parse(fs.readFileSync(path.join(env.CLEANUP_MODELS_OUT,'gemini-3.5-flash-lite/result.json'),'utf8'));
  expect(resultFile.status).toBe('已測');expect(result.stdout).not.toContain('合成專名');
  result=run([],{CASE:'fragments'});expect(result.status,result.stderr).toBe(0);
  summary=JSON.parse(fs.readFileSync(path.join(env.CLEANUP_MODELS_OUT,'summary.json'),'utf8'));
  expect(summary.results[0]).toMatchObject({hits:3,founderFragments:['合成專名'],passed:false});
  const link=path.join(dir,'repo-link');fs.symlinkSync(process.cwd(),link);
  expect(run(['--dry-run'],{CLEANUP_MODELS_OUT:path.join(link,'new-output')}).stderr).toContain('必須在 repo 外');
  expect(run(['--dry-run'],{CLEANUP_MODELS_OUT:'relative-output'}).stderr).toContain('必須在 repo 外');
  expect(run(['--dry-run'],{CLEANUP_VOCAB_DB:''}).stderr).toContain('immutable=1');
  expect(run(['--dry-run'],{CLEANUP_VOCAB_DB:'file:'+db+'?immutable=0'}).stderr).toContain('immutable=1');
  expect(run(['--dry-run'],{CLEANUP_MODELS_OUT:''}).stderr).toContain('必填 CLEANUP_MODELS_OUT');
  expect(run(['--dry-run'],{CLEANUP_MODELS_OUT:process.cwd()}).stderr).toContain('必須在 repo 外');
  expect(run(['--dry-run'],{CLEANUP_VOCAB_DB:`file:${db}`}).stderr).toContain('immutable=1');
 }finally{fs.rmSync(dir,{recursive:true,force:true});}
},30000);
it('大量預測僅建一次 membership 索引，不逐標籤重掃',()=>{
 let reads=0;
 const terms=new Proxy(Array.from({length:1000},(_,i)=>`片${i}`),{get(target,key,receiver){if(typeof key==='string'&&/^\d+$/.test(key))reads++;return Reflect.get(target,key,receiver);}});
 const rows=Array.from({length:1000},(_,i)=>({term:`片${i}`,label:'fragment'}));
 expect(evaluateCleanupModel(rows,terms,[],0,0).hits).toBe(1000);
 expect(reads).toBeLessThanOrEqual(2000);
});
