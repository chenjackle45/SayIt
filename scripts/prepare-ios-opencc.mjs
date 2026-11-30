import { copyFile, mkdir, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { configs } from 'opencc-js/preset/cn2t';

// 只編譯已安裝且由 lockfile 鎖定的配置；不下載、不改寫 golden fixture。
const root = new URL('../', import.meta.url);
const source = new URL('node_modules/opencc-js/', root);
const destination = new URL('ios/Generated/OpenCC/', root);
const config = configs.s2tw;
const groups = [...config.normalizationChain, config.segmentation, ...config.conversionChain];
const header = Buffer.alloc(groups.length * 12);
const chunks = [header];
let offset = header.length;
for (const [index, group] of groups.entries()) {
  const nodes = [{ edges: new Map() }];
  // 與 OpenCC Trie.loadDictGroup 相同：前面的字典覆蓋後面的字典。
  for (const dictionary of group.reverse()) {
    const entries = dictionary.split('|').map(line => line.split(' '));
    for (const [key, value] of entries) {
      let current = 0;
      for (const scalar of key) {
        const cp = scalar.codePointAt(0);
        if (!nodes[current].edges.has(cp)) {
          nodes[current].edges.set(cp, nodes.length);
          nodes.push({ edges: new Map() });
        }
        current = nodes[current].edges.get(cp);
      }
      nodes[current].value = value;
    }
  }
  const nodeTable = Buffer.alloc(nodes.length * 16);
  const edges = [];
  const values = [];
  let valueOffset = 0;
  for (const [i, node] of nodes.entries()) {
    nodeTable.writeUInt32LE(edges.length / 2, i * 16);
    nodeTable.writeUInt32LE(node.edges.size, i * 16 + 4);
    for (const [cp, next] of [...node.edges].sort((a, b) => a[0] - b[0])) edges.push(cp, next);
    const value = node.value === undefined ? null : Buffer.from(node.value);
    nodeTable.writeUInt32LE(valueOffset, i * 16 + 8);
    nodeTable.writeUInt32LE(value === null ? 0xffffffff : value.length, i * 16 + 12);
    if (value !== null) { values.push(value); valueOffset += value.length; }
  }
  const edgeTable = Buffer.alloc(edges.length * 4);
  edges.forEach((value, i) => edgeTable.writeUInt32LE(value, i * 4));
  header.writeUInt32LE(offset, index * 12);
  header.writeUInt32LE(offset + nodeTable.length, index * 12 + 4);
  header.writeUInt32LE(offset + nodeTable.length + edgeTable.length, index * 12 + 8);
  const pool = Buffer.concat(values);
  chunks.push(nodeTable, edgeTable, pool);
  offset += nodeTable.length + edgeTable.length + pool.length;
}
await mkdir(destination, { recursive: true });
// 內容相同就不改寫；不同時先寫暫存檔再 rename，平行建置不會讀到截斷的字表。
const table = Buffer.concat(chunks);
const target = new URL('cn2tw.bin', destination);
const existing = await readFile(target).catch(() => null);
if (!existing || !existing.equals(table)) {
  const temporary = new URL(`cn2tw.bin.${process.pid}.tmp`, destination);
  await writeFile(temporary, table);
  await rename(temporary, target);
}
await rm(new URL('cn2t.js', destination), { force: true });
await copyFile(new URL('LICENSE', source), new URL('LICENSE.opencc-js', destination));
await copyFile(new URL('THIRD_PARTY_LICENSES.md', source), new URL('THIRD_PARTY_LICENSES.md', destination));
console.log(`OpenCC 四 trie 資源已備妥：${fileURLToPath(destination)}（${offset} bytes）`);
