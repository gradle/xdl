// The VS Code extension of the XDL languages, which starts the `xdl-lsp`
// language server for the `.xdls` and `.xdl` files of a workspace. Every
// feature but the line comments of `language-configuration.json` comes from
// the server.
//
// The extension reads the `xdl.*` settings when it activates, and again when
// the user trusts the workspace.
//
// TODO: Continue a comment on Enter in the `onEnterRules` of
// `language-configuration.json`, by the rules of
// `docs/specs/editor-line-comments.md` §2. Today a rule appends one space
// after the slashes, and not the run of blanks. The rules continue no `////`,
// and read a raw string as a regular string, so a `\"` does not end it.

const { LanguageClient, TransportKind } = require('vscode-languageclient/node');
const vscode = require('vscode');
const discovery = require('./discovery');

const SETTING = 'xdl.serverPath';

let client;
// The result of `discovery.findServer` that started `client`.
let server;
let output;
// The promise of the last step that `serialize` chained.
let starting = Promise.resolve();
const cache = discovery.createCache();
// Aborted when the extension deactivates. It stops a run of the wrapper, and a
// find that ends after the abort starts no client.
const abort = new AbortController();

// The root of the window (`docs/specs/server-discovery.md` §4), or null.
//
// Deliberate: the root of a window with no folder is null, and not the
// directory of a file, since VS Code trusts an empty window by default. A
// wrapper above that directory would run with no decision of the user.
function workspaceRoot() {
  const folder = vscode.workspace.workspaceFolders?.find((candidate) => candidate.uri.scheme === 'file');
  return folder?.uri.fsPath ?? null;
}

function clientOptions(config) {
  return {
    documentSelector: [
      { scheme: 'file', language: 'xdls' },
      { scheme: 'file', language: 'xdl' },
    ],
    outputChannel: output,
    initializationOptions: {
      semanticTokens: config.get('semanticTokens') !== false,
      eagerDiagnostics: config.get('eagerDiagnostics') === true,
      inlayHints: {
        defaults: config.get('inlayHints.defaults') === true,
        refinements: config.get('inlayHints.refinements') === true,
        branches: config.get('inlayHints.branches') === true,
        extensions: config.get('inlayHints.extensions') === true,
        composition: config.get('inlayHints.composition') === true,
        preserveLocations: config.get('inlayHints.preserveLocations') !== false,
        tooltipFormat: config.get('inlayHints.tooltipFormat') || 'markdown',
      },
      provenance: {
        codeLens: config.get('provenance.codeLens') === true,
        documentLens: config.get('provenance.documentLens') === true,
      },
    },
  };
}

function log(line) {
  output.appendLine(`[xdl-lsp] ${line}`);
}

function report(wrapperDir, run) {
  vscode.window.withProgress(
    { location: vscode.ProgressLocation.Window, title: `XDL: asking the Gradle of ${wrapperDir} for its tools` },
    () => run,
  );
}

// The server of the window, under the trust of
// `docs/specs/server-discovery.md` §3.1 for the wrapper and for `xdl.serverPath`.
function find(config) {
  return discovery.findServer({
    root: workspaceRoot(),
    override: config.get('serverPath'),
    settingName: SETTING,
    cache,
    allowGradle: async () => vscode.workspace.isTrusted,
    signal: abort.signal,
    log,
    report,
  });
}

async function start(config, found) {
  if (found.error) {
    log(found.error);
    vscode.window.showErrorMessage(found.error, 'Open Settings').then((choice) => {
      if (choice) vscode.commands.executeCommand('workbench.action.openSettings', SETTING);
    });
    return;
  }
  server = found;
  const spawn = discovery.spawnSpec(found.command);
  console.log(`[xdl-lsp] launching server: ${found.command}`);
  client = new LanguageClient(
    'xdl-lsp',
    'xdl-lsp',
    { command: spawn.command, options: spawn.options, transport: TransportKind.stdio },
    clientOptions(config),
  );
  try {
    await client.start();
    console.log('[xdl-lsp] server started');
  } catch (err) {
    console.error('[xdl-lsp] failed to start:', err);
    const sources = { override: `the setting ${SETTING}`, gradle: "the build's Gradle", path: 'PATH' };
    vscode.window.showErrorMessage(
      `xdl-lsp failed to start: ${err?.message ?? err}. The program ${found.command} comes from ${sources[found.source]}.`,
    );
  }
}

// Runs `step` after the steps before it. Without the chain, a grant of trust
// during the first find would start a second client beside the first.
function serialize(step) {
  starting = starting.then(step).catch((err) => log(`${err?.message ?? err}`));
  return starting;
}

function discoverAndStart(config) {
  return serialize(async () => {
    const found = await find(config);
    if (!abort.signal.aborted) await start(config, found);
  });
}

// Finds the server again after a grant of trust
// (`docs/specs/server-discovery.md` §3.1). It reads the settings again, for the
// value of `xdl.serverPath` that the workspace sets, which VS Code gives only in
// a trusted workspace.
function restartWithTrust() {
  return serialize(async () => {
    const config = vscode.workspace.getConfiguration('xdl');
    const found = await find(config);
    if (abort.signal.aborted || found.command === server?.command) return;
    const previous = client;
    client = undefined;
    server = undefined;
    await previous?.stop().catch(() => {});
    await start(config, found);
  });
}

function activate(context) {
  const config = vscode.workspace.getConfiguration('xdl');
  output = vscode.window.createOutputChannel('xdl-lsp');
  context.subscriptions.push(output);

  console.log('[xdl-lsp] activating');
  discoverAndStart(config);

  context.subscriptions.push(
    vscode.workspace.onDidGrantWorkspaceTrust(() => restartWithTrust()),
    {
      dispose: () => {
        abort.abort();
        return client?.stop();
      },
    },
  );

  // Two commands of the Command Palette, which pass the cursor or the file to
  // the server's `xdl.explainValue` and `xdl.showEffectiveDefinition`. These
  // commands take other ids than the server's, since the
  // `ExecuteCommandFeature` of vscode-languageclient registers the server's
  // commands under their own ids.
  context.subscriptions.push(
    vscode.commands.registerCommand('xdl.explainValueAtCursor', () => {
      const editor = vscode.window.activeTextEditor;
      if (!editor || editor.document.languageId !== 'xdl') {
        vscode.window.showInformationMessage('XDL: Explain Value at Cursor requires an active .xdl file.');
        return;
      }
      const { document, selection } = editor;
      vscode.commands.executeCommand(
        'xdl.explainValue',
        document.uri.toString(),
        selection.active.line,
        selection.active.character,
      );
    }),
    vscode.commands.registerCommand('xdl.showEffectiveDefinitionForFile', () => {
      const editor = vscode.window.activeTextEditor;
      if (!editor || editor.document.languageId !== 'xdl') {
        vscode.window.showInformationMessage('XDL: Show Effective Definition requires an active .xdl file.');
        return;
      }
      vscode.commands.executeCommand('xdl.showEffectiveDefinition', editor.document.uri.toString());
    }),
  );
}

function deactivate() {
  abort.abort();
  return client?.stop();
}

module.exports = { activate, deactivate };
