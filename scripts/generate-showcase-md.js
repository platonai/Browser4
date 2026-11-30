#!/usr/bin/env node
/* eslint-disable no-console */
/**
 * showcase-cases.json → showcase-cases.md 生成器
 *
 * 用法: node scripts/generate-showcase-md.js [--check]
 *
 *   (无参数) 从 JSON 读取, 覆盖写入 MD
 *   --check  验证 MD 与 JSON 是否一致, 不一致时退出码 1 (CI 门禁用)
 *
 * 幂等: 同一 JSON 输入 → 同一 MD 输出。
 */

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const STATIC = path.join(ROOT, 'browser4-rest', 'src', 'main', 'resources', 'static');
const JSON_PATH = path.join(STATIC, 'showcase-cases.json');
const MD_PATH = path.join(STATIC, 'showcase-cases.md');

const DIFFICULTY_MAP = {
  easy: '🟢 Easy',
  medium: '🟡 Medium',
  hard: '🔴 Hard',
};

/** 把一段文字拆成短行, 中文按字符, 英文按词 (保持原样更贴近源) */
function wrapPlain(text) {
  if (!text) return '';
  // 保持原样 —— JSON 里的换行已经是作者想要的
  return text;
}

/** 从 category id 生成 GitHub-friendly anchor (## [text](#id) 里的 id) */
function anchorFor(id) {
  return id; // 直接用 id, 和 MD TOC 里写的一致
}

function renderCategoryTitle(cat) {
  // 原始 MD: "## 🌐 网页浏览与信息获取" — 直接拼 icon + zh title
  return `## ${cat.icon} ${cat.title.zh}`;
}

function renderTocEntry(cat) {
  const zhTitle = cat.title.zh;
  const anchor = anchorFor(cat.id);
  return `- ${cat.icon} [${zhTitle}](#${anchor}) — ${cat.examples.length} examples`;
}

function renderExample(cat, ex, idx) {
  const n = idx + 1;
  const zhTitle = ex.title.zh || '';
  const enTitle = ex.title.en || '';

  const lines = [];
  // 标题
  lines.push(`### ${n}. ${ex.emoji} ${zhTitle}`);
  lines.push('');
  // 英文副标题 (斜体)
  if (enTitle && enTitle !== zhTitle) {
    lines.push(`*${enTitle}*`);
    lines.push('');
  }
  // 难度 / 技术栈
  const diffLabel = DIFFICULTY_MAP[ex.difficulty] ?? ex.difficulty;
  const zhTech = ex.tech?.zh || '';
  const enTech = ex.tech?.en || '';
  const techCell = zhTech && enTech ? `${zhTech} / ${enTech}` : (zhTech || enTech);
  lines.push(`- **难度**: ${diffLabel}`);
  lines.push(`- **技术栈**: ${techCell}`);
  lines.push('');
  // 中文描述
  const zhDesc = ex.desc?.zh || '';
  if (zhDesc) {
    lines.push(`**描述**: ${zhDesc}`);
    lines.push('');
  }
  // 英文描述 (斜体)
  const enDesc = ex.desc?.en || '';
  if (enDesc && enDesc !== zhDesc) {
    lines.push(`*${enDesc}*`);
    lines.push('');
  }
  // Prompt
  const zhPrompt = ex.prompt?.zh || '';
  const enPrompt = ex.prompt?.en || '';
  lines.push('**Prompt**:');
  lines.push('');
  if (zhPrompt) {
    lines.push('```');
    lines.push(zhPrompt);
    lines.push('```');
  }
  if (zhPrompt && enPrompt && enPrompt !== zhPrompt) {
    lines.push('');
    lines.push('*English prompt*');
    lines.push('');
    lines.push('```');
    lines.push(enPrompt);
    lines.push('```');
  }
  lines.push('');
  lines.push('---');
  lines.push('');

  return lines.join('\n');
}

function render(json) {
  const out = [];

  // Header
  out.push('# Browser4 Showcase Cases');
  out.push('');
  out.push('> Auto-generated from `showcase-cases.json`');
  out.push('');

  // TOC
  out.push('## 目录');
  out.push('');
  json.categories.forEach(cat => out.push(renderTocEntry(cat)));
  out.push('');
  out.push('---');
  out.push('');

  // Categories
  json.categories.forEach((cat, ci) => {
    out.push(renderCategoryTitle(cat));
    out.push('');

    // English subtitle (斜体)
    const enTitle = cat.title?.en || '';
    const zhTitle = cat.title.zh || '';
    if (enTitle && enTitle !== zhTitle) {
      out.push(`*${enTitle}*`);
      out.push('');
    }

    // 中文分类描述
    const zhDesc = cat.desc?.zh || '';
    if (zhDesc) {
      out.push(zhDesc);
      out.push('');
    }
    // 英文分类描述
    const enDesc = cat.desc?.en || '';
    if (enDesc && enDesc !== zhDesc) {
      out.push(`*${enDesc}*`);
      out.push('');
    }

    // 案例数
    out.push(`共 **${cat.examples.length}** 个案例`);
    out.push('');

    // 每个案例
    cat.examples.forEach((ex, ei) => {
      out.push(renderExample(cat, ex, ei));
    });

    // Category separator (最后一个不要)
    if (ci < json.categories.length - 1) {
      // 上一个 renderExample 结尾已经有 --- 了, 空一行即可
    }
  });

  // 末尾不留多余换行
  while (out.length > 0 && out[out.length - 1] === '') out.pop();
  out.push('');

  return out.join('\n');
}

function main() {
  const args = new Set(process.argv.slice(2));
  const check = args.has('--check');

  if (!fs.existsSync(JSON_PATH)) {
    console.error('JSON 源文件不存在:', JSON_PATH);
    process.exit(1);
  }

  const json = JSON.parse(fs.readFileSync(JSON_PATH, 'utf8'));
  const expectedMd = render(json);

  if (check) {
    if (!fs.existsSync(MD_PATH)) {
      console.error('--check: showcase-cases.md 不存在, 需要重新生成');
      process.exit(1);
    }
    const existing = fs.readFileSync(MD_PATH, 'utf8');
    if (existing === expectedMd) {
      console.log('showcase-cases.md 与 JSON 一致 ✅');
      process.exit(0);
    }
    console.error('showcase-cases.md 与 JSON 不一致 ❌');
    console.error('运行: node scripts/generate-showcase-md.js');
    process.exit(1);
  }

  // 写文件
  fs.writeFileSync(MD_PATH, expectedMd, 'utf8');
  const stat = fs.statSync(MD_PATH);
  console.log(`已写入 ${path.relative(ROOT, MD_PATH)} (${stat.size} bytes)`);
  console.log(`来源: ${path.relative(ROOT, JSON_PATH)}`);
  console.log(`品类: ${json.categories.length} 类 / ${json.categories.reduce((s, c) => s + c.examples.length, 0)} 例`);
}

main();
