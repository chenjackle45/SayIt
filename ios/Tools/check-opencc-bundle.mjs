import { copyFile, mkdir, mkdtemp, readFile, readdir, rename, rm, writeFile } from 'node:fs/promises';
import { execFileSync, spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

// 純 Foundation/Swift 的 .app 直接執行；不開 LaunchServices、不讀鑰匙圈、不連 API。
const root = fileURLToPath(new URL('../../', import.meta.url));
const scratch = await mkdtemp(join(tmpdir(), 'sayit-opencc-bundle-'));
const app = join(scratch, 'OpenCCProbe.app', 'Contents');
const binary = join(app, 'MacOS', 'OpenCCProbe');
try {
  execFileSync(process.execPath, [join(root, 'scripts/prepare-ios-opencc.mjs')]);
  await mkdir(join(app, 'MacOS'), { recursive: true });
  await mkdir(join(app, 'Resources'), { recursive: true });
  await writeFile(join(app, 'Info.plist'), `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict><key>CFBundleIdentifier</key><string>tw.jackle.sayit.thirdcut.opencc-probe</string><key>CFBundleExecutable</key><string>OpenCCProbe</string><key>CFBundlePackageType</key><string>APPL</string></dict></plist>`);
  await copyFile(join(root, 'ios/Generated/OpenCC/cn2tw.bin'), join(app, 'Resources/cn2tw.bin'));
  await copyFile(join(root, 'ios/Tests/Fixtures/opencc-golden.json'), join(app, 'Resources/opencc-golden.json'));
  const shared = join(root, 'ios/Shared');
  const sources = (await readdir(shared)).filter(name => name.endsWith('.swift')).sort().map(name => join(shared, name));
  const probe = join(root, 'ios/Tools/OpenCCBundleProbe.swift');
  const compile = selected => execFileSync('xcrun', ['swiftc', '-parse-as-library', '-module-cache-path', join(scratch, 'module-cache'), ...selected, probe, '-o', binary]);
  compile(sources);
  process.stdout.write(execFileSync(binary));

  // 主 App 沒有自己的字表，要讀得到內嵌鍵盤裡的那一份。
  const plugin = join(app, 'PlugIns/SayItKeyboard.appex');
  const own = join(app, 'Resources/cn2tw.bin');
  await mkdir(plugin, { recursive: true });
  await rename(own, join(plugin, 'cn2tw.bin'));
  execFileSync(binary);
  console.log('主 App 讀內嵌鍵盤的字表：PASS');
  await rename(join(plugin, 'cn2tw.bin'), own);

  // 同一資源與probe，實際編譯預設URL=nil的來源副本；必須被三例probe攔下。
  const converter = join(shared, 'TraditionalChineseConverter.swift');
  const original = await readFile(converter, 'utf8');
  const mutant = original.replace('resourceURL: URL? = TraditionalChineseConverter.bundledURL()', 'resourceURL: URL? = nil');
  if (mutant === original) throw new Error('初始化簽名已改變，請更新本項消融');
  const mutantPath = join(scratch, 'TraditionalChineseConverter.swift');
  await writeFile(mutantPath, mutant);
  compile([...sources.filter(path => path !== converter), mutantPath]);
  const rejected = spawnSync(binary, [], { encoding: 'utf8' });
  if (rejected.status !== 1 || !rejected.stderr.includes('找不到繁中轉換資源')) {
    throw new Error('預設URL=nil變體未以缺資源原因拒絕');
  }
  console.log('預設URL=nil消融：已轉紅（找不到繁中轉換資源）');

  const enhancement = join(shared, 'TextEnhancement.swift');
  const enhancementSource = await readFile(enhancement, 'utf8');
  const foreground = enhancementSource.replace(
    'try await Task.detached { try TraditionalChineseConverter.shared.convert(text) }.value',
    'try TraditionalChineseConverter.shared.convert(text)');
  if (foreground === enhancementSource) throw new Error('背景轉換入口已改變，請更新本項消融');
  const foregroundPath = join(scratch, 'TextEnhancement.swift');
  await writeFile(foregroundPath, foreground);
  compile([...sources.filter(path => path !== enhancement), foregroundPath]);
  const blocked = spawnSync(binary, [], { encoding: 'utf8' });
  if (blocked.status !== 1 || !blocked.stderr.includes('預設轉換必須延後載入一次並在背景執行')) {
    throw new Error('移除背景 Task 的變體未被 production 入口檢查攔下');
  }
  console.log('移除背景 Task 消融：已轉紅（production 入口變成主執行緒轉換）');
} finally {
  await rm(scratch, { recursive: true, force: true });
}
