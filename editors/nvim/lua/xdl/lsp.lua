-- The client of `xdl-lsp` that both ftplugins start, one for each root
-- (`docs/specs/server-discovery.md` §4). The first `.xdls` or `.xdl` buffer of
-- a root starts the client of both filetypes, since a later buffer of the root
-- joins that client. With one configuration for both, the client has the
-- configuration that either ftplugin would give it.

local discovery = require("xdl.discovery")

local M = {}

local SETTING = "vim.g.xdl_lsp_cmd"

-- The root, the workspace folder of the client, must be the directory of the
-- root build. A sync writes its manifest under the `.gradle/xdl/` of that
-- directory (`docs/specs/multiverse-manifest.md` §1). The server reads it
-- under each workspace folder, and not under a parent directory.
--
-- Deliberate: a build file is not a marker. Each subproject has one, and a
-- buffer would take the directory of its subproject as its root.
--
-- TODO: Give a build below its repository's root its own root. Today
-- `vim.fs.root` tests the markers in order (Neovim 0.12), so a `.git` above
-- the settings file takes precedence. The root is then the repository's root,
-- and the search for the wrapper of the build starts there.
local root_markers = { ".git", "settings.gradle.xdl", "settings.gradle.kts", "settings.gradle" }

local function find_root()
  return (vim.fs and vim.fs.root and vim.fs.root(0, root_markers)) or vim.fn.getcwd()
end

-- Whether the built-in LSP completion of Neovim is enabled in buffer `bufnr`.
-- This function looks for the `CompleteDone` autocommand that
-- `vim.lsp.completion.enable` adds to the buffer, since `vim.lsp.completion`
-- has no query for it.
-- `nvim_get_autocmds` throws on a group that does not exist, which this
-- function reads as not enabled. After an omni completion, it reads built-in
-- completion as enabled (see the `TODO` in `trigger_suggest`).
local function builtin_completion_enabled(bufnr)
  local ok, autocmds = pcall(vim.api.nvim_get_autocmds, {
    event = "CompleteDone",
    buffer = bufnr,
    group = ("nvim.lsp.completion_%d"):format(bufnr),
  })
  return ok and #autocmds > 0
end

-- Re-opens the completion popup at the caret, for the client action
-- `editor.action.triggerSuggest`. The server puts the action on the item of a
-- union-typed property, whose branches the popup then offers. It also puts it
-- on the item of a package segment.
--
-- Deliberate: the client of `xdl-lsp` handles the action, and not the global
-- `vim.lsp.commands`. That table serves the clients of every server, and an
-- entry there would also answer the action for the clients of other servers.
local function trigger_suggest()
  -- No popup opens outside insert mode. In normal mode, the `<C-x><C-o>`
  -- below would read as the jump-list `<C-o>` and move the cursor.
  if not vim.startswith(vim.api.nvim_get_mode().mode, "i") then
    return
  end

  -- The frontends that own their popup, nvim-cmp and blink.cmp, come first,
  -- since the popup that opens again must be the popup the user completes
  -- with.
  --
  -- Deliberate: the probes read `package.loaded`, and do not call `require`.
  -- A frontend in use is loaded when an item is accepted, and a probe then
  -- loads no plugin that the user has not set up.
  local cmp = package.loaded["cmp"]
  if cmp then
    cmp.complete()
    return
  end

  local blink = package.loaded["blink.cmp"]
  if blink then
    blink.show()
    return
  end

  -- Built-in completion, from Neovim 0.11, drives only the clients enabled in
  -- the buffer, and does nothing when there is none.
  --
  -- TODO: Re-open the popup after a plain omni completion. Today the omnifunc
  -- adds the same `CompleteDone` autocommand when it runs (Neovim 0.12).
  -- `builtin_completion_enabled` then reads built-in completion as enabled,
  -- and `vim.lsp.completion.get` opens no popup.
  local bufnr = vim.api.nvim_get_current_buf()
  if vim.lsp.completion and builtin_completion_enabled(bufnr) then
    vim.lsp.completion.get()
    return
  end

  -- Any other setup, Neovim 0.10 included, completes with the omnifunc that
  -- Neovim sets in a buffer with an LSP client.
  if vim.bo[bufnr].omnifunc ~= "" then
    vim.api.nvim_feedkeys(vim.keycode("<C-x><C-o>"), "n", false)
  end
end

local function notify(message, level)
  vim.notify("xdl-lsp: " .. message, level)
end

local function client_config(cmd, root)
  return {
    name = "xdl-lsp",
    cmd = cmd,
    root_dir = root,
    filetypes = { "xdls", "xdl" },
    init_options = vim.g.xdl_lsp_init_options,
    commands = {
      ["editor.action.triggerSuggest"] = trigger_suggest,
    },
  }
end

-- The buffers that wait for the find of their root, by root.
local pending = {}
-- The roots whose error of `docs/specs/server-discovery.md` §1.4 was shown.
local reported = {}

local function running_client(root)
  for _, client in ipairs(vim.lsp.get_clients({ name = "xdl-lsp" })) do
    if client.root_dir == root then
      return client
    end
  end
  return nil
end

--- Starts the `xdl-lsp` client of the current buffer when its program is
--- found, or attaches the buffer to a running one.
function M.start()
  local bufnr = vim.api.nvim_get_current_buf()
  local root = find_root()

  -- Deliberate: a buffer of a root whose client runs attaches to that client
  -- with no find, and does not leave the reuse to `vim.lsp.start`. A find after
  -- a failure of the wrapper runs it again (`docs/specs/server-discovery.md`
  -- §1.3).
  local client = running_client(root)
  if client then
    vim.lsp.buf_attach_client(bufnr, client.id)
    return
  end
  if pending[root] then
    table.insert(pending[root], bufnr)
    return
  end

  pending[root] = { bufnr }
  discovery.find({
    root = root,
    override = vim.g.xdl_lsp_cmd,
    mode = vim.g.xdl_lsp_gradlew,
    setting_name = SETTING,
    notify = notify,
  }, function(found, err)
    local buffers = pending[root]
    pending[root] = nil
    if not found then
      if not reported[root] then
        reported[root] = true
        notify(err, vim.log.levels.ERROR)
      end
      return
    end
    for _, buffer in ipairs(buffers) do
      if vim.api.nvim_buf_is_valid(buffer) then
        vim.lsp.start(client_config(found.cmd, root), { bufnr = buffer })
      end
    end
  end)
end

return M
