// The rule of `docs/specs/server-discovery.md`, as `discovery.js` follows it,
// over fake `gradlew` scripts in temporary directories. `node --test` in
// `editors/code/` runs the tests.

'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { test, beforeEach, afterEach } = require('node:test');

const discovery = require('../discovery');

// TODO: Test the Windows paths of `docs/specs/server-discovery.md` §1.1 and §4.
// Today the fake wrappers are POSIX shell scripts, and the tests that run them
// are skipped on Windows.
const posix = process.platform !== 'win32';

let tmp;

beforeEach(() => {
  tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'xdl discovery '));
});

afterEach(() => {
  fs.rmSync(tmp, { recursive: true, force: true });
});

function write(file, text, mode = 0o644) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, text);
  fs.chmodSync(file, mode);
  return file;
}

function fakeServer(toolsDir) {
  return write(path.join(toolsDir, 'bin', 'xdl-lsp'), '#!/bin/sh\nexit 0\n', 0o755);
}

function fakeBuild(buildDir, { url = 'https://example.invalid/gradle-9.0-bin.zip', script }) {
  if (url !== null) {
    write(path.join(buildDir, 'gradle', 'wrapper', 'gradle-wrapper.properties'), `distributionUrl=${url.replace(':', '\\:')}\n`);
  }
  write(path.join(buildDir, 'gradlew'), `#!/bin/sh\necho run >> "${path.join(tmp, 'runs')}"\n${script}\n`, 0o755);
  return buildDir;
}

function printing(toolsDir) {
  return `pwd > "${path.join(tmp, 'cwd')}"\nprintf '%s\\n' "${toolsDir}"`;
}

function runs() {
  try {
    return fs.readFileSync(path.join(tmp, 'runs'), 'utf8').split('\n').filter((line) => line !== '').length;
  } catch {
    return 0;
  }
}

// The `PATH` of a test with no `xdl-lsp` on it, which holds the programs that
// the fake scripts run.
const SYSTEM_PATH = ['/usr/bin', '/bin'].join(path.delimiter);

function emptyPath() {
  return { PATH: SYSTEM_PATH };
}

function pathWithServer() {
  const bin = path.join(tmp, 'path bin');
  write(path.join(bin, 'xdl-lsp'), '#!/bin/sh\nexit 0\n', 0o755);
  return { PATH: [bin, SYSTEM_PATH].join(path.delimiter), bin };
}

function find(options) {
  const lines = [];
  const result = discovery.findServer({
    settingName: 'xdl.serverPath',
    env: emptyPath(),
    log: (line) => lines.push(line),
    ...options,
  });
  return result.then((value) => ({ ...value, lines }));
}

test('the override wins, and no wrapper runs', { skip: !posix }, async () => {
  const tools = path.join(tmp, 'dist', 'tools');
  fakeServer(tools);
  const build = fakeBuild(path.join(tmp, 'build'), { script: printing(tools) });

  const found = await find({ root: build, override: '/opt/xdl/bin/xdl-lsp' });

  assert.deepEqual([found.command, found.source], ['/opt/xdl/bin/xdl-lsp', 'override']);
  assert.equal(runs(), 0);
});

test('a wrapper above the root runs in its directory, and a path with a space names the program', { skip: !posix }, async () => {
  const tools = path.join(tmp, 'gradle home with space', 'tools');
  const program = fakeServer(tools);
  const build = fakeBuild(path.join(tmp, 'the build'), { script: printing(tools) });
  const root = path.join(build, 'sub', 'project');
  fs.mkdirSync(root, { recursive: true });

  const found = await find({ root });

  assert.deepEqual([found.command, found.source], [program, 'gradle']);
  assert.equal(fs.realpathSync(fs.readFileSync(path.join(tmp, 'cwd'), 'utf8').trim()), fs.realpathSync(build));
  assert.ok(found.lines.some((line) => line.startsWith('Asking the Gradle of')));
});

test('an older Gradle falls back to PATH, with one line that says so', { skip: !posix }, async () => {
  const build = fakeBuild(path.join(tmp, 'build'), {
    script: `echo "Unknown command-line option '--print-tools-path'." >&2\nexit 1`,
  });
  const env = pathWithServer();

  const found = await find({ root: build, env });

  assert.deepEqual([found.command, found.source], [path.join(env.bin, 'xdl-lsp'), 'path']);
  assert.equal(found.lines.filter((line) => line.includes('has no XDL tools')).length, 1);
});

test('a Gradle with no tools directory falls back to PATH', { skip: !posix }, async () => {
  const build = fakeBuild(path.join(tmp, 'build'), {
    script: `echo "Cannot print the tools path: the Gradle installation in '/x' has no 'tools' directory." >&2\nexit 1`,
  });

  const found = await find({ root: build, env: pathWithServer() });

  assert.equal(found.source, 'path');
  assert.ok(found.lines.some((line) => line.includes('has no XDL tools')));
});

test('a printed directory with no server falls back', { skip: !posix }, async () => {
  const tools = path.join(tmp, 'dist', 'tools');
  fs.mkdirSync(path.join(tools, 'bin'), { recursive: true });
  const build = fakeBuild(path.join(tmp, 'build'), { script: printing(tools) });

  const found = await find({ root: build, env: pathWithServer() });

  assert.equal(found.source, 'path');
});

test('another failure falls back with its exit code, and is not cached', { skip: !posix }, async () => {
  const build = fakeBuild(path.join(tmp, 'build'), { script: 'echo "could not download" >&2\nexit 3' });
  const cache = discovery.createCache();

  const first = await find({ root: build, env: pathWithServer(), cache });
  await find({ root: build, env: pathWithServer(), cache });

  assert.equal(first.source, 'path');
  assert.ok(first.lines.some((line) => line.includes('exit 3: could not download')));
  assert.equal(runs(), 2);
});

test('no wrapper falls back to PATH', { skip: !posix }, async () => {
  const root = path.join(tmp, 'no build');
  fs.mkdirSync(root);

  const found = await find({ root, env: pathWithServer() });

  assert.equal(found.source, 'path');
  assert.equal(runs(), 0);
});

test('with no server anywhere, the error names the three ways out', { skip: !posix }, async () => {
  const root = path.join(tmp, 'no build');
  fs.mkdirSync(root);

  const found = await find({ root });

  assert.equal(found.command, undefined);
  assert.match(found.error, /Gradle with XDL support/);
  assert.match(found.error, /xdl-lsp on PATH/);
  assert.match(found.error, /xdl\.serverPath/);
});

test('two builds of one distributionUrl run the command once', { skip: !posix }, async () => {
  const tools = path.join(tmp, 'dist', 'tools');
  const program = fakeServer(tools);
  const first = fakeBuild(path.join(tmp, 'first'), { script: printing(tools) });
  const second = fakeBuild(path.join(tmp, 'second'), { script: printing(tools) });
  const cache = discovery.createCache();

  const answers = [await find({ root: first, cache }), await find({ root: second, cache })];

  assert.deepEqual(answers.map((found) => found.command), [program, program]);
  assert.equal(runs(), 1);
});

test('two finds at once share one run', { skip: !posix }, async () => {
  const tools = path.join(tmp, 'dist', 'tools');
  fakeServer(tools);
  const build = fakeBuild(path.join(tmp, 'build'), { script: `sleep 0.3\n${printing(tools)}` });
  const cache = discovery.createCache();

  const answers = await Promise.all([find({ root: build, cache }), find({ root: build, cache })]);

  assert.deepEqual(answers.map((found) => found.source), ['gradle', 'gradle']);
  assert.equal(runs(), 1);
});

test('a cached program that vanished is looked up again', { skip: !posix }, async () => {
  const oldTools = path.join(tmp, 'old', 'tools');
  const newTools = path.join(tmp, 'new', 'tools');
  const oldProgram = fakeServer(oldTools);
  const newProgram = fakeServer(newTools);
  const answer = write(path.join(tmp, 'answer'), oldTools);
  const build = fakeBuild(path.join(tmp, 'build'), { script: `cat "${answer}"; echo` });
  const cache = discovery.createCache();

  const first = await find({ root: build, cache });
  fs.rmSync(oldProgram);
  fs.writeFileSync(answer, newTools);
  const second = await find({ root: build, cache });

  assert.deepEqual([first.command, second.command], [oldProgram, newProgram]);
  assert.equal(runs(), 2);
});

test('a build with no wrapper properties is cached by its directory', { skip: !posix }, async () => {
  const tools = path.join(tmp, 'dist', 'tools');
  fakeServer(tools);
  const build = fakeBuild(path.join(tmp, 'build'), { url: null, script: printing(tools) });
  const cache = discovery.createCache();

  await find({ root: build, cache });
  await find({ root: build, cache });

  assert.equal(runs(), 1);
  assert.equal(discovery.cacheKey(build), `wrapper:${build}`);
});

test('a wrapper the user does not allow never runs', { skip: !posix }, async () => {
  const tools = path.join(tmp, 'dist', 'tools');
  fakeServer(tools);
  const build = fakeBuild(path.join(tmp, 'build'), { script: printing(tools) });
  const asked = [];

  const found = await find({
    root: build,
    env: pathWithServer(),
    allowGradle: async (dir) => {
      asked.push(dir);
      return false;
    },
  });

  assert.equal(found.source, 'path');
  assert.deepEqual(asked, [build]);
  assert.equal(runs(), 0);
  assert.ok(found.lines.some((line) => line.includes('not trusted')));
});

test('the distributionUrl of the properties is read with its escapes undone', () => {
  write(path.join(tmp, 'gradle', 'wrapper', 'gradle-wrapper.properties'),
    '#comment\ndistributionBase=GRADLE_USER_HOME\ndistributionUrl=https\\://services.gradle.org/distributions/gradle-9.0-bin.zip\n');

  assert.equal(discovery.distributionUrl(tmp), 'https://services.gradle.org/distributions/gradle-9.0-bin.zip');
  assert.equal(discovery.cacheKey(tmp), 'https://services.gradle.org/distributions/gradle-9.0-bin.zip');
});

test('a relative distributionUrl is cached with its wrapper directory', () => {
  write(path.join(tmp, 'gradle', 'wrapper', 'gradle-wrapper.properties'), 'distributionUrl=../dist/gradle.zip\n');

  assert.equal(discovery.cacheKey(tmp), `${tmp}|../dist/gradle.zip`);
});

test('Windows names the batch files, and starts a batch file through the shell', () => {
  assert.equal(discovery.wrapperName('win32'), 'gradlew.bat');
  assert.equal(discovery.serverName('win32'), 'xdl-lsp.bat');
  assert.deepEqual(discovery.spawnSpec('C:\\Gradle Home\\tools\\bin\\xdl-lsp.bat', 'win32'),
    { command: '"C:\\Gradle Home\\tools\\bin\\xdl-lsp.bat"', options: { shell: true } });
  assert.deepEqual(discovery.spawnSpec('/opt/tools/bin/xdl-lsp', 'linux'), { command: '/opt/tools/bin/xdl-lsp', options: {} });
});
