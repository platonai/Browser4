'use strict';

/**
 * Consistency checks for the static agent console page.
 *
 * These are the invariants that break silently in a single 6.8k-line document:
 * a translation key that only exists in one language, a CSS token used but never
 * defined (or defined only for the dark palette), and a `$('id')` lookup whose
 * element was renamed or deleted. `AgentConsolePageTest` (Kotlin) guards the
 * packaging and the endpoint/control contract; this file guards the data inside.
 */

const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');

const { loadConsole } = require('./agent-console.harness');

const LIGHT_MARKER = ':root[data-theme="light"]';

const page = loadConsole();
const style = page.style;
const lightAt = style.indexOf(LIGHT_MARKER);
assert.notEqual(lightAt, -1, `the page must declare a ${LIGHT_MARKER} block`);
const darkTokens = customProperties(style.slice(0, lightAt));
const lightTokens = customProperties(style.slice(lightAt));

/**
 * Tokens that intentionally exist only in the dark block: shared gradients,
 * the font stack and the two layout variables. Everything else must have a
 * light value, otherwise the light palette inherits a dark colour.
 */
const SHARED_TOKENS = [
  '--grad-brand',
  '--grad-primary',
  '--grad-primary-hover',
  '--mono',
  '--sidebar-w',
  '--composer-h',
];

/**
 * Elements this page no longer renders but still looks up behind a null guard.
 * Kept as an allowlist (instead of deleting the guards) so the lookup check can
 * stay strict about every other id.
 */
const OPTIONAL_ELEMENT_HOOKS = ['backendPill', 'retryLastTaskBtn', 'toggleRunMinimalBtn'];

function customProperties(block) {
  const names = new Set();
  for (const match of block.matchAll(/(?<![-\w])(--[a-z0-9][a-z0-9-]*)\s*:/g)) names.add(match[1]);
  return names;
}

function sorted(values) {
  return Array.from(values).sort();
}

test('the console script is syntactically valid', () => {
  assert.doesNotThrow(
    () => new vm.Script(page.scripts[0].source, { filename: 'agent.js' }),
    'agent.js does not parse',
  );
});

test('the shell is structure only: one script tag and one stylesheet link', () => {
  assert.ok(page.html.includes('<script src="./agent.js"></script>'), 'the shell loads the console script');
  assert.ok(page.html.includes('<link rel="stylesheet" href="./agent.css">'), 'the shell loads the stylesheet');
  assert.equal((page.html.match(/<script\b/g) || []).length, 1, 'no extra script tags');
  assert.equal((page.html.match(/<link\b/g) || []).length, 1, 'no extra link tags');
  assert.equal((page.html.match(/<style\b/g) || []).length, 0, 'styles must live in agent.css');
  assert.ok(page.style.includes(':root {'), 'agent.css carries the palette');
});

test('the application script is found and initializes nothing when loaded', () => {
  // `loadConsole` throws unless the `const boot = () => { … };` wrapper and the
  // trailing `init();` are intact, so reaching this line proves the harness sees
  // the real script.
  assert.ok(page.source.includes('"use strict";'));
  assert.ok(page.source.length > 100000, 'the application script looks truncated');
});

test('the Chinese and English dictionaries carry the same keys', () => {
  const { zh, en } = page.dictionaries();
  assert.deepEqual(sorted(Object.keys(en)), sorted(Object.keys(zh)));
});

test('no dictionary entry is empty', () => {
  const { zh, en } = page.dictionaries();
  for (const [language, dictionary] of [['zh', zh], ['en', en]]) {
    for (const [key, value] of Object.entries(dictionary)) {
      assert.equal(typeof value, 'string', `${language}:${key} must be a string`);
      assert.notEqual(value.trim(), '', `${language}:${key} is empty`);
    }
  }
});

test('a key uses the same placeholders in both languages', () => {
  const { zh, en } = page.dictionaries();
  const placeholders = (value) => sorted(new Set(
    Array.from(String(value).matchAll(/\{(\w+)\}/g), (match) => match[1]),
  ));
  for (const key of Object.keys(zh)) {
    assert.deepEqual(placeholders(en[key]), placeholders(zh[key]), `placeholder mismatch for ${key}`);
  }
});

test('every literal translation key exists in the dictionaries', () => {
  const { zh, en } = page.dictionaries();
  const used = new Set(
    Array.from(page.source.matchAll(/(?<![\w$.])t\(\s*'([^']+)'/g), (match) => match[1]),
  );
  assert.ok(used.size > 200, `expected the page to translate many keys, found ${used.size}`);
  const missing = sorted(used).filter((key) => !(key in zh) || !(key in en));
  assert.deepEqual(missing, [], 'translation keys used by the script but missing from a dictionary');
});

test('every data-i18n attribute names an existing key', () => {
  const { zh } = page.dictionaries();
  const attributes = new Set(
    Array.from(page.html.matchAll(/data-i18n(?:-title|-placeholder|-aria|-content)?="([^"]+)"/g), (match) => match[1]),
  );
  assert.ok(attributes.size > 100, `expected many localized attributes, found ${attributes.size}`);
  const missing = sorted(attributes).filter((key) => !(key in zh));
  assert.deepEqual(missing, [], 'data-i18n attributes naming a missing key');
});

test('every CSS custom property in use is defined', () => {
  const defined = new Set([...darkTokens, ...lightTokens]);
  const used = new Set(
    Array.from(style.matchAll(/var\(\s*(--[a-z0-9][a-z0-9-]*)/g), (match) => match[1]),
  );
  assert.ok(used.size > 50, `expected many token reads, found ${used.size}`);
  const missing = sorted(used).filter((name) => !defined.has(name));
  assert.deepEqual(missing, [], 'var(--token) reads with no definition');
});

test('the light palette redefines every token except the shared ones', () => {
  const notRedeclared = sorted(
    Array.from(darkTokens).filter((name) => !lightTokens.has(name) && !SHARED_TOKENS.includes(name)),
  );
  assert.deepEqual(notRedeclared, [], 'tokens that would stay dark in the light palette');
  const unusedAllowlist = SHARED_TOKENS.filter((name) => !darkTokens.has(name));
  assert.deepEqual(unusedAllowlist, [], 'the shared-token allowlist names tokens that no longer exist');
});

test('the light palette introduces no token the dark palette lacks', () => {
  const lightOnly = sorted(Array.from(lightTokens).filter((name) => !darkTokens.has(name)));
  assert.deepEqual(lightOnly, [], 'light-only tokens have no dark value');
});

test('every $("id") lookup points at an element in the markup', () => {
  const markup = page.html
    .replace(/<style>[\s\S]*?<\/style>/g, '')
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, '');
  const declared = new Set(Array.from(markup.matchAll(/\bid="([^"]+)"/g), (match) => match[1]));
  const lookedUp = new Set(Array.from(page.source.matchAll(/\$\(\s*'([^']+)'\s*\)/g), (match) => match[1]));

  const missing = sorted(lookedUp).filter((id) => !declared.has(id) && !OPTIONAL_ELEMENT_HOOKS.includes(id));
  assert.deepEqual(missing, [], 'a lookup whose element does not exist (throws at runtime)');

  const staleHooks = OPTIONAL_ELEMENT_HOOKS.filter((id) => !lookedUp.has(id));
  assert.deepEqual(staleHooks, [], 'the optional-hook allowlist has entries the page no longer looks up');
});

test('the markup declares no duplicate ids', () => {
  const markup = page.html
    .replace(/<style>[\s\S]*?<\/style>/g, '')
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, '');
  const counts = new Map();
  for (const match of markup.matchAll(/\bid="([^"]+)"/g)) {
    counts.set(match[1], (counts.get(match[1]) || 0) + 1);
  }
  const duplicates = sorted(counts).filter((id) => counts.get(id) > 1);
  assert.deepEqual(duplicates, [], 'duplicate ids make getElementById pick an arbitrary element');
});
