'use strict';

const { execFileSync } = require('node:child_process');
const fs = require('node:fs');
const path = require('node:path');

const REPOSITORY = 'https://github.com/gradle/xdl';
const DIRECTORY = 'editors/code';

// The git ref of the README links: `main` for a snapshot, else the release tag
// of `.github/workflows/release-vscode-extension.yml`.
function gitRef(version) {
  return version.includes('-') ? 'main' : `vscode-extension-v${version}`;
}

// Packages the extension with vsce.
//
// Deliberate: the base URLs of the README links are given, since vsce ignores
// `repository.directory`.
function main(args) {
  const { version } = JSON.parse(fs.readFileSync(path.join(__dirname, 'package.json'), 'utf8'));
  const ref = gitRef(version);
  const license = path.join(__dirname, 'LICENSE');
  const vsce = path.join(__dirname, 'node_modules', '@vscode', 'vsce', 'vsce');
  // Without a `LICENSE`, vsce prompts, which a CI job cannot answer.
  fs.copyFileSync(path.join(__dirname, '..', '..', 'LICENSE'), license);
  try {
    execFileSync(process.execPath, [
      vsce, 'package',
      '--baseContentUrl', `${REPOSITORY}/blob/${ref}/${DIRECTORY}`,
      '--baseImagesUrl', `${REPOSITORY}/raw/${ref}/${DIRECTORY}`,
      ...args,
    ], { cwd: __dirname, stdio: 'inherit' });
  } finally {
    fs.rmSync(license, { force: true });
  }
}

if (require.main === module) {
  main(process.argv.slice(2));
}

module.exports = { gitRef };
