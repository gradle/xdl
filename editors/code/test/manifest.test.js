// The defaults of `package.json` for the highlighting by semantic tokens: the
// setting `xdl.semanticTokens`, and the editor's setting for each language that
// `package.json` contributes.

'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');

const manifest = require('../package.json');

test('the semantic tokens are on by default', () => {
  assert.equal(manifest.contributes.configuration.properties['xdl.semanticTokens'].default, true);
});

test('each language turns on the semantic highlighting of the editor', () => {
  for (const { id } of manifest.contributes.languages) {
    assert.deepEqual(manifest.contributes.configurationDefaults[`[${id}]`], {
      'editor.semanticHighlighting.enabled': true,
    });
  }
});
