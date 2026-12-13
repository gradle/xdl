// The version of `package.json` in `package-lock.json`, as the release
// procedure sets it; see `contributing/releasing-editors.md`,
// "The version and the changelog".

'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');

const packageJson = require('../package.json');
const packageLock = require('../package-lock.json');

test('package-lock.json holds the version of package.json', () => {
  assert.equal(packageLock.version, packageJson.version);
  assert.equal(packageLock.packages[''].version, packageJson.version);
});
