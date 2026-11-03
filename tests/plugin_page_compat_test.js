'use strict';
// The manager's page host runs on the watch's WebView 83 (Chrome 83). A page script that calls
// a newer API throws on the watch while it works in a desktop browser, so the scripts shipped
// in this repository are scanned for the APIs that arrived later.
const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..', 'plugins');
const NEWER = [
  [/\.replaceChildren\s*\(/, 'replaceChildren (Chrome 86)'],
  [/\.replaceAll\s*\(/, 'replaceAll (Chrome 85)'],
  [/\.at\s*\(\s*-?\d/, 'Array/String.at (Chrome 92)'],
  [/\bstructuredClone\s*\(/, 'structuredClone (Chrome 98)'],
  [/\|\|=|&&=|\?\?=/, 'logical assignment (Chrome 85)'],
  [/\.findLast(Index)?\s*\(/, 'findLast (Chrome 97)'],
  [/Object\.hasOwn\s*\(/, 'Object.hasOwn (Chrome 93)'],
  [/AbortSignal\.timeout\s*\(/, 'AbortSignal.timeout (Chrome 103)'],
  [/\.toSorted\s*\(|\.toReversed\s*\(/, 'toSorted/toReversed (Chrome 110)'],
  [/\bcrypto\.randomUUID\s*\(/, 'crypto.randomUUID (Chrome 92)']
];

let checked = 0;
const problems = [];
fs.readdirSync(root, { withFileTypes: true }).forEach(entry => {
  if (!entry.isDirectory()) return;
  const pages = path.join(root, entry.name, 'page');
  if (!fs.existsSync(pages)) return;
  fs.readdirSync(pages).filter(name => name.endsWith('.js')).forEach(name => {
    const lines = fs.readFileSync(path.join(pages, name), 'utf8').split('\n');
    lines.forEach((line, index) => {
      if (/^\s*\/\//.test(line)) return;
      NEWER.forEach(([pattern, label]) => {
        if (pattern.test(line)) problems.push(entry.name + '/page/' + name + ':' + (index + 1) + ' ' + label);
      });
    });
    checked++;
  });
});
if (problems.length) {
  console.error('plugin_page_compat_test: FAILED\n' + problems.join('\n'));
  process.exit(1);
}
console.log('plugin_page_compat_test: OK (' + checked + ' page script' + (checked === 1 ? '' : 's') + ')');
