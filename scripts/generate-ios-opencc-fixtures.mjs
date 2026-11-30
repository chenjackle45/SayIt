import { writeFile } from 'node:fs/promises';
import { convertSimplifiedToTraditional } from '../src/lib/simplifiedToTraditional.ts';

// 明確執行才更新；預期值由正式 Mac converter 產生，建置不執行本檔。
const phrases = [
  '里面的头发', '面条', '台湾周末发表回复', '后台系统已经恢复正常',
  '干净的衣服晒干以后再收起来', '开发团队准备发布新的软件', '这个计划需要重新讨论',
  '数据库里的资料还没有同步', '记录显示今天的会议取消了', '请把文件复制到这个文件夹',
  '我们周末去台北买书', '老板说这个项目可以继续进行', '电脑的内存和硬盘都要检查',
  '电话里面听不清楚你的声音', '这条道路正在维修', '我的头发已经长长了',
  '这里有一碗热汤和面条', '他的回复让我觉得很开心', '后台运行的时候不要关机',
  '安装完成以后需要重新启动', '这份报告里的数字不正确', '请将帐号名称和密码分开保存',
  '今天下午我们会讨论网络安全', '现在可以通过键盘输入繁体中文', '这个软件可以录音并转换文字',
  '请确认麦克风的权限已经开启', '云端同步可能需要一点时间', '这件事情应该由负责人决定',
  '明天的飞机会准时起飞', '台风来的时候请待在室内', '这家饭店提供免费的早餐',
  '松树后面有一只猫', '发票可以存到手机里面', '重复的资料应该保留最新一笔',
  '请先保存再关闭窗口', '这个设备支持蓝牙连接', '学习新的技术需要耐心',
  '这里的气候很适合种花', '网站上的说明已经更新', '请将这个词加入字典',
];
const contexts = ['', '。请确认以后回复。', '，这是今天的记录。', '。我们明天再讨论。', '，完成后请通知我。', '。谢谢你的帮助。'];
const vectors = phrases.flatMap(text => contexts.map(context => {
  const input = text + context;
  return { input, expected: convertSimplifiedToTraditional(input) };
}));
await writeFile(new URL('../ios/Tests/Fixtures/opencc-golden.json', import.meta.url), JSON.stringify(vectors, null, 2) + '\n');
console.log(`由 Mac converter 產生 ${vectors.length} 筆 OpenCC golden`);
