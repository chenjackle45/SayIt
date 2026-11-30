import fs from 'node:fs';
import { chromium } from '@playwright/test';
const out='/private/tmp/sayit-fidelity';
fs.mkdirSync(out+'/mock', { recursive:true });
const browser=await chromium.launch(process.env.PLAYWRIGHT_EXECUTABLE_PATH ? { executablePath:process.env.PLAYWRIGHT_EXECUTABLE_PATH } : {});
const page=await browser.newPage({viewport:{width:1440,height:1100},deviceScaleFactor:1});
const errors=[]; page.on('pageerror',e=>errors.push(e.message));
await page.goto(new URL('../../docs/demos/ios-keyboard/v2.html', import.meta.url).href);
await page.waitForTimeout(300);
await page.check('input[name=q2][value="只放「言」圖示"]');
const states=['voice-idle','voice-recording','voice-busy','voice-done','voice-error-net','voice-error-key','type-abc','type-123','type-fix','card-noaccess','pending'];
const measured={};
for(const theme of ['dark','light']) for(const state of states){
 await page.evaluate(({theme,state})=>{
  const d=window.__sayitDemo;
  d.S.page='alpha'; d.S.shift=false; d.S.sample=0; d.S.text=''; d.S.caret=0; d.S.last=null;
  d.setDev('faceid'); d.setTheme(theme); d.pickState('idle');
  if(state==='voice-recording')d.pickState('rec');
  if(state==='voice-busy')d.pickState('busy');
  if(state==='voice-done')d.pickState('done');
  if(state.startsWith('voice-error-')){d.S.err=state.endsWith('net')?'net':'key';d.pickState('err');}
  if(state.startsWith('type-')){d.setMode('type');d.setTab(state==='type-fix'?'fix':'abc');}
  if(state==='card-noaccess')d.setEnv('access',false);
  if(state==='pending'){d.S.pending='場地沒換，一樣在信義區那間。';d.setVS('idle');}
  document.querySelector('#screen').classList.add('no-anim');
 },{theme,state});
 if(state==='type-123')await page.click('#pane-abc [data-act=page][data-to=num]');
 await page.waitForTimeout(100);
 if(state==='voice-recording') await page.evaluate(()=>window.__sayitDemo.setVS('rec',{sec:7}));
 // 截圖前凍結動畫；每個狀態重新設定為相同秒數。
 await page.evaluate(()=>document.querySelectorAll('#screen *').forEach(e=>e.getAnimations().forEach(a=>a.pause())));
 measured[state+'-'+theme]=await page.evaluate(()=>{
  const root=document.querySelector('#screen'),r=root.getBoundingClientRect(), c=getComputedStyle(root);
  const vars={}; for(const x of Array.from(c).filter(x=>x.startsWith('--')))vars[x]=c.getPropertyValue(x).trim();
  const selectors=['.kb-ext','.tbar','.brand img','.tog','.tog .track','.tog .thumb','.v-hint','.v-main','#lkey','#lkey .cap','#capsule','#capsule .shell','.round.r','.round.r .cap','.v-bottom','.v-bottom .space','.v-bottom .ret','.vcard','.row.r0','.row.r1','.row.r2','.row.r3'];
  const elements={};for(const s of selectors){const e=root.querySelector(s);if(!e)continue;const b=e.getBoundingClientRect(),v=getComputedStyle(e);elements[s]={x:b.x-r.x,y:b.y-r.y,w:b.width,h:b.height,radius:v.borderRadius,background:v.backgroundColor,color:v.color,font:v.fontSize,weight:v.fontWeight,shadow:v.boxShadow};}
  return {vars,elements};
 });
 await page.locator('#screen').screenshot({path:out+'/mock/'+state+'-'+theme+'.png'});
}
fs.writeFileSync(out+'/measurements.json',JSON.stringify(measured,null,2));
fs.writeFileSync(out+'/browser-errors.json',JSON.stringify(errors));
await browser.close();console.log('22 張 393×852 PNG；錯誤 '+errors.length);
