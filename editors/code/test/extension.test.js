// The start of the server by `extension.js`, with the trust of
// `docs/specs/server-discovery.md` §3.1 and the root of §4, over fakes of the
// modules `vscode` and `vscode-languageclient/node`. The tests also assert the
// `semanticTokens` option that the server gets. `node --test` in
// `editors/code/` runs the tests.

'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const Module = require('node:module');
const os = require('node:os');
const path = require('node:path');
const { test, beforeEach, afterEach } = require('node:test');

// The tests run with no `npm install`, and VS Code gives `vscode` only to an
// extension that it runs. The resolver maps both names to the entries of
// `require.cache` that `install` writes.
const FAKES = ['vscode', 'vscode-languageclient/node'];
const resolveFilename = Module._resolveFilename;
Module._resolveFilename = function resolve(request, ...rest) {
  return FAKES.includes(request) ? `fake:${request}` : resolveFilename.call(this, request, ...rest);
};

let tmp;
let savedPath;
let fake;

function install(name, exports) {
  require.cache[`fake:${name}`] = { id: name, filename: name, loaded: true, exports };
}

function fakeEditor({ trusted, settings = {}, root }) {
  const state = {
    trusted,
    lines: [],
    errors: [],
    progress: [],
    clients: [],
    trustListeners: [],
  };
  install('vscode', {
    workspace: {
      get isTrusted() {
        return state.trusted;
      },
      workspaceFolders: root ? [{ uri: { scheme: 'file', fsPath: root } }] : undefined,
      getConfiguration: () => ({ get: (key) => settings[key] }),
      onDidGrantWorkspaceTrust: (listener) => {
        state.trustListeners.push(listener);
        return { dispose() {} };
      },
    },
    window: {
      createOutputChannel: () => ({ appendLine: (line) => state.lines.push(line), dispose() {} }),
      withProgress: (options, task) => {
        state.progress.push(options.title);
        return task();
      },
      showErrorMessage: (message) => {
        state.errors.push(message);
        return Promise.resolve(undefined);
      },
      showInformationMessage: () => Promise.resolve(undefined),
    },
    commands: { registerCommand: () => ({ dispose() {} }), executeCommand: () => Promise.resolve() },
    ProgressLocation: { Window: 10 },
  });
  install('vscode-languageclient/node', {
    TransportKind: { stdio: 0 },
    LanguageClient: class {
      constructor(id, name, serverOptions, clientOptions) {
        this.serverOptions = serverOptions;
        this.clientOptions = clientOptions;
        this.stopped = false;
        state.clients.push(this);
      }

      start() {
        return Promise.resolve();
      }

      stop() {
        this.stopped = true;
        return Promise.resolve();
      }
    },
  });
  return state;
}

function activate(state) {
  const extension = path.join(__dirname, '..', 'extension.js');
  delete require.cache[require.resolve(extension)];
  const module = require(extension);
  fake = { module, state };
  module.activate({ subscriptions: [] });
  return module;
}

async function until(condition) {
  const deadline = Date.now() + 5000;
  while (!condition()) {
    if (Date.now() > deadline) throw new Error('timed out');
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
}

function write(file, text, mode = 0o755) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, text);
  fs.chmodSync(file, mode);
  return file;
}

function sampleBuild() {
  const tools = path.join(tmp, 'gradle home', 'tools');
  const program = write(path.join(tools, 'bin', 'xdl-lsp'), '#!/bin/sh\n');
  const build = path.join(tmp, 'build');
  write(path.join(build, 'gradlew'), `#!/bin/sh\necho run >> "${path.join(tmp, 'runs')}"\nprintf '%s\\n' "${tools}"\n`);
  return { build, program };
}

function pathServer() {
  return write(path.join(tmp, 'path bin', 'xdl-lsp'), '#!/bin/sh\n');
}

function runs() {
  return fs.existsSync(path.join(tmp, 'runs'));
}

beforeEach(() => {
  tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'xdl extension '));
  savedPath = process.env.PATH;
  process.env.PATH = ['/usr/bin', '/bin'].join(path.delimiter);
});

afterEach(async () => {
  await fake?.module.deactivate();
  fake = undefined;
  process.env.PATH = savedPath;
  fs.rmSync(tmp, { recursive: true, force: true });
});

const posix = process.platform !== 'win32';

test('a trusted workspace starts the server of the build\'s Gradle', { skip: !posix }, async () => {
  const { build, program } = sampleBuild();
  const state = fakeEditor({ trusted: true, root: build });

  activate(state);
  await until(() => state.clients.length === 1);

  assert.equal(state.clients[0].serverOptions.command, program);
  assert.equal(state.progress.length, 1);
});

test('the server gets the semantic tokens option, on when the setting has no value', { skip: !posix }, async () => {
  const onPath = pathServer();
  process.env.PATH = [path.dirname(onPath), process.env.PATH].join(path.delimiter);

  const unset = fakeEditor({ trusted: true });
  activate(unset);
  await until(() => unset.clients.length === 1);
  assert.equal(unset.clients[0].clientOptions.initializationOptions.semanticTokens, true);
  await fake.module.deactivate();

  const off = fakeEditor({ trusted: true, settings: { semanticTokens: false } });
  activate(off);
  await until(() => off.clients.length === 1);
  assert.equal(off.clients[0].clientOptions.initializationOptions.semanticTokens, false);
});

test('an untrusted workspace runs no wrapper, and starts the server on PATH', { skip: !posix }, async () => {
  const { build } = sampleBuild();
  const onPath = pathServer();
  process.env.PATH = [path.dirname(onPath), process.env.PATH].join(path.delimiter);
  const state = fakeEditor({ trusted: false, root: build });

  activate(state);
  await until(() => state.clients.length === 1);

  assert.equal(state.clients[0].serverOptions.command, onPath);
  assert.equal(runs(), false);
  assert.ok(state.lines.some((line) => line.includes('not trusted')));
});

test('granting trust restarts the server with the build\'s', { skip: !posix }, async () => {
  const { build, program } = sampleBuild();
  const onPath = pathServer();
  process.env.PATH = [path.dirname(onPath), process.env.PATH].join(path.delimiter);
  const state = fakeEditor({ trusted: false, root: build });

  activate(state);
  await until(() => state.clients.length === 1);
  state.trusted = true;
  state.trustListeners.forEach((listener) => listener());
  await until(() => state.clients.length === 2);

  assert.equal(state.clients[0].stopped, true);
  assert.equal(state.clients[1].serverOptions.command, program);
});

test('granting trust keeps a server that the setting names', { skip: !posix }, async () => {
  const { build } = sampleBuild();
  const state = fakeEditor({ trusted: false, root: build, settings: { serverPath: '/opt/xdl-lsp' } });

  activate(state);
  await until(() => state.clients.length === 1);
  state.trusted = true;
  state.trustListeners.forEach((listener) => listener());
  await new Promise((resolve) => setTimeout(resolve, 200));

  assert.equal(state.clients.length, 1);
  assert.equal(state.clients[0].serverOptions.command, '/opt/xdl-lsp');
  assert.equal(runs(), false);
});

test('with no server anywhere, the error names the three ways out, and no client starts', { skip: !posix }, async () => {
  const state = fakeEditor({ trusted: true, root: tmp });

  activate(state);
  await until(() => state.errors.length === 1);

  assert.equal(state.clients.length, 0);
  assert.match(state.errors[0], /Gradle with XDL support.*xdl-lsp on PATH.*xdl\.serverPath/);
});

test('a window with no folder runs no wrapper', { skip: !posix }, async () => {
  sampleBuild();
  const onPath = pathServer();
  process.env.PATH = [path.dirname(onPath), process.env.PATH].join(path.delimiter);
  const state = fakeEditor({ trusted: true, root: undefined });

  activate(state);
  await until(() => state.clients.length === 1);

  assert.equal(state.clients[0].serverOptions.command, onPath);
  assert.equal(runs(), false);
});
