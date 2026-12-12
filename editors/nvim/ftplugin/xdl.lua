-- The setup of a `.xdl` buffer: tree-sitter highlighting and folding, the
-- indentation, the client of the language server, and two commands that call
-- the server.

vim.treesitter.start()
-- TODO: Continue a `//` or `///` comment on Enter and on `o` and `O`
-- (`docs/specs/editor-line-comments.md` §2). Today this ftplugin sets no
-- `comments` and no `formatoptions` flag, and Neovim continues no comment in
-- a `.xdl` buffer.

-- TODO: Toggle a `///` line as content, as `docs/specs/editor-line-comments.md`
-- §1 says. Today `gc` reads `commentstring`, and uncomments `/// doc` as
-- `/ doc`.
vim.bo.commentstring = "// %s"
-- An identifier of the configuration language may hold a `-`, as the map key
-- `groovy-core` does (`README.md`, "Names And Keywords"). With `-` in
-- `iskeyword`, the word motions and `<cword>` take such an identifier as one
-- word.
vim.opt_local.iskeyword:append("-")

-- Two spaces for each level, with no tab, as in the canonical format
-- (`docs/specs/canonical-format.md` §1.4).
vim.bo.shiftwidth = 2
vim.bo.softtabstop = 2
vim.bo.expandtab = true

-- See `apply_fold_settings` in `xdls.lua`.
local function apply_fold_settings()
  vim.opt_local.foldmethod = "expr"
  vim.opt_local.foldexpr = "v:lua.vim.treesitter.foldexpr()"
  vim.opt_local.foldlevel = 99
end

apply_fold_settings()
vim.api.nvim_create_autocmd("BufWinEnter", {
  buffer = 0,
  callback = apply_fold_settings,
  desc = "Re-apply tree-sitter fold settings to new windows showing this buffer",
})

require("xdl.lsp").start()

-- The server writes the text of each command to a file, and sends
-- `window/showDocument` for it. Neovim 0.10 and later opens the file with no
-- handler here.
vim.api.nvim_buf_create_user_command(0, "XdlExplain", function()
  local params = vim.lsp.util.make_position_params()
  vim.lsp.buf_request(0, "workspace/executeCommand", {
    command = "xdl.explainValue",
    arguments = { params.textDocument.uri, params.position.line, params.position.character },
  })
end, { desc = "xdl-lsp: explain the composed value under the cursor" })

vim.api.nvim_buf_create_user_command(0, "XdlEffective", function()
  vim.lsp.buf_request(0, "workspace/executeCommand", {
    command = "xdl.showEffectiveDefinition",
    arguments = { vim.uri_from_bufnr(0) },
  })
end, { desc = "xdl-lsp: show this document's whole effective definition" })
