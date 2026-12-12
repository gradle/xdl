-- The setup of a `.xdls` buffer: tree-sitter highlighting and folding, the
-- comment leaders, the indentation, and the client of the language server.

-- TODO: Give a name spelled as a structural keyword the highlight of its
-- position. Today it takes the highlight of the keyword. Its `identifier`
-- keeps the keyword as an anonymous child (see `_name` in
-- `tree-sitter/tree-sitter-xdls/grammar.js`). Neovim gives the capture of that
-- child precedence over the later name patterns of
-- `tree-sitter/tree-sitter-xdls/queries/highlights.scm`.
vim.treesitter.start()

-- TODO: Toggle a `///` line as content, as `docs/specs/editor-line-comments.md`
-- §1 says. Today `gc` reads `commentstring`, and uncomments `/// doc` as
-- `/ doc`.
vim.bo.commentstring = "// %s"
-- The leaders continue a comment on Enter and on `o` and `O`
-- (`docs/specs/editor-line-comments.md` §2). `///` comes first, since Neovim
-- takes the first leader that matches a line.
--
-- TODO: Continue a comment that follows code, and continue a `////` run with
-- `////`. Today Neovim continues no comment after code, and continues `////`
-- as `///`.
vim.bo.comments = ":///,://"
vim.opt_local.formatoptions:append("ro")

-- Two spaces for each level, with no tab, as in the canonical format
-- (`docs/specs/canonical-format.md` §1.4).
vim.bo.shiftwidth = 2
vim.bo.softtabstop = 2
vim.bo.expandtab = true

-- The fold options are local to a window, and Neovim runs a ftplugin only in
-- the window that loads the buffer. The `BufWinEnter` autocommand sets them in
-- each later window of the buffer, such as a window that `:sbuffer` opens. A
-- `foldlevel` of 99 opens every fold.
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
