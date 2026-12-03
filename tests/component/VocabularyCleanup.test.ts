import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { mount, flushPromises } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import { reactive } from "vue";
import VocabularyCleanup from "../../src/components/vocabulary/VocabularyCleanup.vue";
import { useVocabularyCleanupStore } from "../../src/stores/useVocabularyCleanupStore";
import i18n from "../../src/i18n";
const mocks=vi.hoisted(()=>({ candidates:vi.fn(), fetch:vi.fn(), key:vi.fn(),remove:vi.fn(),restore:vi.fn(),success:vi.fn(),warning:vi.fn(),error:vi.fn() }));
const settings=reactive({hasLlmApiKey:false,selectedLlmProviderId:"groq",selectedLlmModelId:"test-model",llmProviderDisplayName:"Groq",readApiKeyForRequest:mocks.key});
vi.mock("../../src/stores/useSettingsStore",()=>({useSettingsStore:()=>settings}));
vi.mock("../../src/stores/useVocabularyStore",()=>({useVocabularyStore:()=>({getCleanupCandidates:mocks.candidates,removeTermWithUndo:mocks.remove,restoreTerm:mocks.restore})}));
vi.mock("@tauri-apps/plugin-http",()=>({fetch:mocks.fetch}));
vi.mock("vue-sonner",()=>({toast:{success:mocks.success,warning:mocks.warning,error:mocks.error}}));
beforeEach(()=>{setActivePinia(createPinia());settings.hasLlmApiKey=false;vi.clearAllMocks();i18n.global.locale.value="zh-TW";});
afterEach(()=>{document.body.innerHTML="";});
it("無金鑰按鈕停用並引導，完全不打 API",async()=>{
 const w=mount(VocabularyCleanup,{global:{plugins:[i18n]}});
 expect(w.get('button').attributes('disabled')).toBeDefined();expect(w.text()).toContain('填入 AI 整理金鑰');
 await w.get('button').trigger('click');expect(mocks.candidates).not.toHaveBeenCalled();expect(mocks.fetch).not.toHaveBeenCalled();w.unmount();
});
it("送出前列全部實送詞、服務模型與預估；README.md 預設未勾，common 不顯示",async()=>{
 settings.hasLlmApiKey=true;
 const make=(term:string)=>({id:term,term,source:'ai',weight:1,correctionCount:1,isReviewed:true,createdAt:'',lastCorrectedAt:null});
 mocks.candidates.mockResolvedValue({extension:[make('README.md')],ai:[make('片'),make('保留常用詞')]});
 const w=mount(VocabularyCleanup,{attachTo:document.body,global:{plugins:[i18n]}});
 await w.get('button').trigger('click');await flushPromises();
 expect(document.body.textContent).toContain('Groq · test-model');expect(document.body.textContent).toContain('預估 1 次');
 expect(document.querySelector('details')!.textContent).toContain('片');expect(document.querySelector('details')!.textContent).not.toContain('README.md');
 mocks.key.mockResolvedValue('key');mocks.fetch.mockResolvedValue({ok:true,json:async()=>({choices:[{message:{content:'{"common":["保留常用詞"],"fragment":["片"]}'}}]})});
 const s=useVocabularyCleanupStore();await s.run();await flushPromises();
 expect(document.querySelector('[role=dialog]')!.textContent).not.toContain('保留常用詞');
 expect(document.querySelector('[role=dialog]')!.textContent).toContain('片');
 expect(document.querySelector('[role=checkbox]')?.getAttribute('data-state')).toBe('unchecked');
 expect(document.body.textContent).toContain('README.md');expect(document.body.textContent).not.toContain('一般用詞');
 const deleteButton=Array.from(document.querySelectorAll('button')).find(b=>b.textContent?.includes('刪除已勾選'))!;
 expect(deleteButton.disabled).toBe(true);
 await (document.querySelector('[role=checkbox]') as HTMLButtonElement).click();await flushPromises();
 expect(s.selected).toEqual(['README.md']);
 await (document.querySelector('[role=checkbox]') as HTMLButtonElement).click();await flushPromises();expect(s.selected).toEqual([]);
 s.busy=true;await flushPromises();const close=Array.from(document.querySelectorAll('button')).find(b=>b.textContent==='關閉')!;expect(close.disabled).toBe(true);
 s.busy=false;await flushPromises();close.click();await flushPromises();expect(document.querySelector('[role=dialog]')).toBeNull();w.unmount();
});

it("刪除 toast 僅計成功快照；復原衝突與錯誤分別通知，成功才顯示已復原",async()=>{
 settings.hasLlmApiKey=true;
 const a={id:'A.md',term:'A.md',source:'ai',weight:1,correctionCount:1,isReviewed:true,createdAt:'',lastCorrectedAt:null};
 const snapshot={entry:a,replacements:[]};
 mocks.candidates.mockResolvedValue({extension:[a],ai:[]});
 const w=mount(VocabularyCleanup,{attachTo:document.body,global:{plugins:[i18n]}});
 await w.get('button').trigger('click');await flushPromises();const s=useVocabularyCleanupStore();s.started=true;s.selected=['A.md'];await flushPromises();
 const deletion=()=>Array.from(document.querySelectorAll('button')).find(b=>b.textContent?.includes('刪除已勾選'))!;
 mocks.remove.mockResolvedValue(null);deletion().click();await flushPromises();expect(mocks.success).not.toHaveBeenCalled();expect(s.extension).toEqual([a]);expect(s.selected).toEqual([]);expect(mocks.warning).toHaveBeenCalledWith('已略過 1 個（剛被修改或改正過）');mocks.warning.mockClear();
 await s.prepare();s.started=true;s.selected=['A.md'];await flushPromises();mocks.remove.mockResolvedValue(snapshot);deletion().click();await flushPromises();
 expect(mocks.success.mock.calls[0][0]).toBe('已刪除 1 個詞');
 const undo=mocks.success.mock.calls[0][1].action.onClick;
 mocks.restore.mockRejectedValueOnce(new Error(i18n.global.t('dictionary.inbox.restoreConflict')));await undo();
 expect(mocks.warning.mock.calls[0][0]).toContain('A.md');expect(mocks.success).toHaveBeenCalledTimes(1);
 mocks.restore.mockRejectedValueOnce(new Error('disk'));await undo();expect(mocks.error).toHaveBeenCalledWith('無法復原「A.md」：disk');expect(mocks.success).toHaveBeenCalledTimes(1);
 mocks.restore.mockResolvedValue(undefined);await undo();expect(mocks.success).toHaveBeenLastCalledWith(i18n.global.t('dictionary.inbox.restored'));w.unmount();
});
it("處理中拒絕 Dialog 關閉事件",async()=>{
 settings.hasLlmApiKey=true;mocks.candidates.mockResolvedValue({extension:[],ai:[]});
 const w=mount(VocabularyCleanup,{global:{plugins:[i18n]}});await w.get('button').trigger('click');await flushPromises();
 const s=useVocabularyCleanupStore();s.busy=true;
 w.findComponent({name:'Dialog'}).vm.$emit('update:open',false);await flushPromises();
 expect(w.findComponent({name:'Dialog'}).props('open')).toBe(true);s.busy=false;w.unmount();
});

it.each([
 ['zh-TW','、','已刪除 1 個詞','無法復原「A.md」：disk'],
 ['zh-CN','、','已删除 1 个词','无法恢复“A.md”：disk'],
 ['en',', ','Deleted 1 term','Could not restore “A.md”: disk'],
 ['ja','、',null,'「A.md」を復元できませんでした：disk'],
 ['ko',', ',null,'“A.md” 복원 실패: disk'],
] as const)('%s 復原分隔與錯誤語句，英文單複數', async (locale, separator, deleted, error) => {
 i18n.global.locale.value=locale;
 const t=i18n.global.t;
 expect(t('dictionary.cleanup.termSeparator')).toBe(separator);
 const a={id:'A.md',term:'A.md',source:'ai' as const,weight:1,correctionCount:1,isReviewed:true,createdAt:'',lastCorrectedAt:null};
 const s=useVocabularyCleanupStore();mocks.restore.mockRejectedValue(new Error('disk'));
 expect(await s.restore([{entry:a,replacements:[]}])).toEqual({skipped:[],errors:[error]});
 if(deleted) expect(t('dictionary.cleanup.deleted',{count:1},1)).toBe(deleted);
 if(locale==='en') {
  expect(t('dictionary.cleanup.deleted',{count:2},2)).toBe('Deleted 2 terms');
  expect(t('dictionary.cleanup.deleteSkipped',{count:1},1)).toContain('1 term (');
  expect(t('dictionary.cleanup.deleteSkipped',{count:2},2)).toContain('2 terms (');
  expect(t('dictionary.cleanup.estimate',{count:1,calls:1},1)).toBe('Check 1 AI term. Estimated requests: 1.');
  expect(t('dictionary.cleanup.estimate',{count:2,calls:1},2)).toBe('Check 2 AI terms. Estimated requests: 1.');
 }
 for(const key of ['rateLimited','requestFailed','timeout','deleteSkipped']) expect(t(`dictionary.cleanup.${key}`,{count:2},2)).not.toContain(`dictionary.cleanup.${key}`);
});

it("英文 UI 使用單數預估與多詞復原分隔符",async()=>{
 settings.hasLlmApiKey=true;i18n.global.locale.value='en';
 const make=(term:string)=>({id:term,term,source:'ai' as const,weight:1,correctionCount:1,isReviewed:true,createdAt:'',lastCorrectedAt:null});
 const a=make('A.md'),b=make('B.md');mocks.candidates.mockResolvedValue({extension:[a,b],ai:[make('片')]});
 const w=mount(VocabularyCleanup,{attachTo:document.body,global:{plugins:[i18n]}});
 await w.get('button').trigger('click');await flushPromises();expect(document.body.textContent).toContain('Check 1 AI term. Estimated requests: 1.');
 const s=useVocabularyCleanupStore();s.started=true;s.selected=['A.md','B.md'];mocks.remove.mockImplementation(id=>Promise.resolve({entry:make(id),replacements:[]}));await flushPromises();
 Array.from(document.querySelectorAll('button')).find(b=>b.textContent?.includes('Delete selected'))!.click();await flushPromises();
 mocks.restore.mockRejectedValue(new Error(i18n.global.t('dictionary.inbox.restoreConflict')));
 await mocks.success.mock.calls[0][1].action.onClick();expect(mocks.warning).toHaveBeenCalledWith('Skipped restore because names already exist: A.md, B.md');w.unmount();
});
