// The tests of `gitRef` in `package.js`.

'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');

const { gitRef } = require('../package.js');

test('a version with a qualifier links to main', () => {
  assert.equal(gitRef('0.1.0-SNAPSHOT'), 'main');
});

test('a release version links to its tag', () => {
  assert.equal(gitRef('0.1.0'), 'vscode-extension-v0.1.0');
});
