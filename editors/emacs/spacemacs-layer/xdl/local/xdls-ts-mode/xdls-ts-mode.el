;;; xdls-ts-mode.el --- Major mode for the XDL schema language via tree-sitter -*- lexical-binding: t; -*-
;;
;; URL: https://github.com/gradle/xdl
;; Keywords: languages
;; Package-Requires: ((emacs "29.1"))
;;
;;; Commentary:
;;
;; The tree-sitter major mode of the XDL schema language (`.xdls').  Its
;; font-lock rules follow
;; `tree-sitter/tree-sitter-xdls/queries/highlights.scm' with the faces of
;; Emacs, and leave out the `@namespace' captures of the query.
;;
;;; Code:

(require 'treesit)

(defvar xdls-ts-mode--this-file
  (or load-file-name buffer-file-name)
  "Absolute path of this file, captured at load time.")

;; The rebuild task of the grammar writes the library at this path, with
;; the suffix `.so' on every platform (see `registerRebuildGrammarTask' in
;; `tree-sitter/build.gradle.kts').
(defvar xdls-ts-mode--grammar-source
  (when xdls-ts-mode--this-file
    (expand-file-name "../../../../../../tree-sitter/tree-sitter-xdls/xdls.so"
                      (file-name-directory xdls-ts-mode--this-file)))
  "Path to the compiled xdls tree-sitter grammar in the source repo.")

(defun xdls-ts-mode--ensure-grammar-link ()
  "Symlink the compiled grammar into Emacs's tree-sitter dir.
Creates `libtree-sitter-xdls.so' in the `tree-sitter/' directory of
`user-emacs-directory' (such as `~/.emacs.d/tree-sitter/'), pointing at
the .so built under the source repo.  Idempotent; silent if the
source is missing (i.e., the grammar hasn't been built yet)."
  (when (and xdls-ts-mode--grammar-source
             (file-exists-p xdls-ts-mode--grammar-source))
    (let* ((dir (expand-file-name "tree-sitter/" user-emacs-directory))
           (target (expand-file-name "libtree-sitter-xdls.so" dir)))
      (unless (file-exists-p target)
        (make-directory dir t)
        (make-symbolic-link xdls-ts-mode--grammar-source target t)))))

;; TODO: Link a grammar that is built after this file is loaded.  Today
;; only the load of this file makes the link, so the mode reports a missing
;; grammar until the file is loaded again, as at a restart of Emacs.
(xdls-ts-mode--ensure-grammar-link)

(defun xdls-ts-mode--defun-name (node)
  "Return the name identifier text of a top-level decl NODE.
Used by `treesit-defun-name-function' so `which-function-mode' and
`add-log-current-defun' show e.g. \"JavaLibrary\" for a root."
  (treesit-node-text (treesit-node-child-by-field-name node "name") t))

(defcustom xdls-ts-mode-indent-offset 2
  "Number of columns for each indent level in `xdls-ts-mode'."
  :type 'integer
  :group 'xdls)

;; The rules of the closing brackets come before the rules of a body, since
;; `treesit-simple-indent' takes the first rule that matches a line.
;; Placed after them, they would give a `}' on its own line the indent of
;; the body.
(defvar xdls-ts-mode--indent-rules
  `((xdls
     ((parent-is "source_file") column-0 0)
     ((node-is "}") parent-bol 0)
     ((node-is "]") parent-bol 0)
     ((parent-is "root_decl") parent-bol xdls-ts-mode-indent-offset)
     ((parent-is "record_decl") parent-bol xdls-ts-mode-indent-offset)
     ((parent-is "trait_decl") parent-bol xdls-ts-mode-indent-offset)
     ((parent-is "extension_decl") parent-bol xdls-ts-mode-indent-offset)
     ((parent-is "body_block") parent-bol xdls-ts-mode-indent-offset)
     ((parent-is "list_type") parent-bol xdls-ts-mode-indent-offset)
     ((parent-is "map_type") parent-bol xdls-ts-mode-indent-offset)
     (no-node parent-bol 0)))
  "Tree-sitter indent rules for `xdls-ts-mode'.")

(defvar xdls-ts-mode--syntax-table
  (let ((table (make-syntax-table)))
    (modify-syntax-entry ?/  ". 12" table)
    (modify-syntax-entry ?\n ">"    table)
    (modify-syntax-entry ?{  "(}"   table)
    (modify-syntax-entry ?}  "){"   table)
    (modify-syntax-entry ?\[ "(]"   table)
    (modify-syntax-entry ?\] ")["   table)
    (modify-syntax-entry ?\" "\""   table)
    (modify-syntax-entry ?_  "_"    table)
    table)
  "Syntax table for `xdls-ts-mode'. XDLS identifiers are ASCII without `-'.")

;; The grammar of the schema language has a `doc_comment' node for each
;; `///' line, and the `:offset' leaves out its `///'.  Emacs joins the
;; ranges of the nodes into one embedded `markdown_inline' parser, as
;; `injection.combined' does in
;; `tree-sitter/tree-sitter-xdls/queries/injections.scm'.
;;
;; Deliberate: the mode highlights only the inline elements of Markdown,
;; such as emphasis, code spans and links.  It does not highlight the
;; blocks, such as fenced code blocks, headings and lists.  The blocks take
;; a second injection, of the block grammar, and a workaround for the
;; queries of `treesit' on included ranges that are not contiguous.
(defvar xdls-ts-mode--range-settings
  (when (treesit-language-available-p 'markdown_inline)
    (treesit-range-rules
     :embed 'markdown_inline
     :host 'xdls
     :offset '(3 . 0)
     '((doc_comment) @capture)))
  "Range settings for embedded markdown_inline parsing of `///' doc comments.")

(defvar xdls-ts-mode--font-lock-settings
  (treesit-font-lock-rules
   :language 'xdls
   :feature 'comment
   '((line_comment) @font-lock-comment-face
     (doc_comment)  @font-lock-doc-face)

   ;; TODO: Give `raw_string_literal' the string face too
   ;; (`README.md', "Raw Strings").  Today no rule names it, and a raw
   ;; string has no face.
   :language 'xdls
   :feature 'string
   '((string_literal)  @font-lock-string-face
     (escape_sequence) @font-lock-escape-face
     (symbol_literal)  @font-lock-string-face)

   ;; TODO: Give a name spelled as a structural keyword the face of its
   ;; position.  Today it takes `font-lock-keyword-face'.  Its `identifier'
   ;; keeps the keyword as an anonymous child (see `_name' in
   ;; `tree-sitter/tree-sitter-xdls/grammar.js').  This feature comes before
   ;; the `type' and `definition' features, whose rules do not override a
   ;; face.
   :language 'xdls
   :feature 'keyword
   '(["root" "record" "trait" "extension" "type"
      "package" "import" "with" "for"
      "closed"
      ;; The refinement keywords other than `it' and `length'.  This
      ;; pattern matches no name spelled `where', `matches' or `in' outside
      ;; a refinement (see `refined_type' in
      ;; `tree-sitter/tree-sitter-xdls/grammar.js').
      "where" "matches" "in"]
     @font-lock-keyword-face
     ;; The subjects of a predicate, which the highlights query captures as
     ;; `@variable.builtin'.
     ["it" "length"] @font-lock-builtin-face)

   :language 'xdls
   :feature 'constant
   '((bool_literal) @font-lock-constant-face)

   :language 'xdls
   :feature 'number
   '((int_literal)   @font-lock-number-face
     (float_literal) @font-lock-number-face)

   :language 'xdls
   :feature 'type
   '((primitive_type)                                       @font-lock-builtin-face
     (root_decl   name: (identifier) @font-lock-type-face)
     (record_decl     name: (identifier) @font-lock-type-face)
     (trait_decl      name: (identifier) @font-lock-type-face)
     (extension_decl  name: (identifier) @font-lock-type-face)
     (type_alias_decl name: (identifier) @font-lock-type-face)
     (type_ref (qualified_name (identifier) @font-lock-type-face)))

   :language 'xdls
   :feature 'definition
   '((body_block    name: (identifier) @font-lock-variable-name-face)
     (property_decl name: (identifier) @font-lock-property-name-face))

   :language 'xdls
   :feature 'bracket
   '(["{" "}" "[" "]"] @font-lock-bracket-face)

   :language 'xdls
   :feature 'delimiter
   '([":" "=" "." "?" "|" "&"] @font-lock-delimiter-face))
  "Tree-sitter font-lock settings for `xdls-ts-mode'.")

;; Deliberate: each pattern is anchored under an `inline' node, and is not
;; written at the top level.  Its reason is not recorded.
;;
;; Deliberate: the rules prepend their faces, and do not append them.  A
;; prepended face takes precedence over the `font-lock-doc-face' of the
;; `doc_comment' rule, and an appended face does not.
(defvar xdls-ts-mode--markdown-inline-font-lock
  (when (treesit-language-available-p 'markdown_inline)
    (treesit-font-lock-rules
     :language 'markdown_inline
     :feature 'markup
     :override 'prepend
     '((inline (emphasis) @italic)
       (inline (strong_emphasis) @bold)
       (inline (code_span) @font-lock-constant-face)
       (inline (shortcut_link (link_text) @link))
       (inline (full_reference_link) @link)
       (inline (collapsed_reference_link) @link)
       (inline (inline_link) @link)
       (inline (uri_autolink) @link))))
  "Font-lock rules for embedded markdown_inline content in xdls doc comments.")

;;;###autoload
(define-derived-mode xdls-ts-mode prog-mode "XDLS"
  "Major mode for editing XDLS (XDL Schema Language) files, using tree-sitter."
  :syntax-table xdls-ts-mode--syntax-table
  (cond
   ((not (treesit-available-p))
    (error "Emacs was built without tree-sitter support"))
   ((not (treesit-ready-p 'xdls))
    (error "xdls tree-sitter grammar not found.  Run `./gradlew :tree-sitter:rebuildXdlsGrammar` and reload"))
   (t
    (treesit-parser-create 'xdls)
    (setq-local treesit-font-lock-settings
                (append xdls-ts-mode--font-lock-settings
                        (or xdls-ts-mode--markdown-inline-font-lock '())))
    (setq-local treesit-range-settings xdls-ts-mode--range-settings)
    (setq-local treesit-font-lock-feature-list
                '((comment string markup)
                  (keyword type definition)
                  (constant number)
                  (bracket delimiter)))
    ;; Anchored, since `treesit' matches the regexp against a part of a node
    ;; type too.
    (setq-local treesit-defun-type-regexp
                (rx bos
                    (or "root_decl"
                        "record_decl"
                        "trait_decl"
                        "extension_decl"
                        "type_alias_decl")
                    eos))
    (setq-local treesit-defun-name-function #'xdls-ts-mode--defun-name)
    ;; TODO: Toggle a `///' line as content, and a `////' line by its first two
    ;; slashes, as `docs/specs/editor-line-comments.md' §1 says.  Today
    ;; `comment-start-skip' takes the whole run of slashes, so `comment-line'
    ;; turns `/// doc' into `doc' and `//// x' into `x'.
    (setq-local comment-start "// ")
    (setq-local comment-end   "")
    (setq-local comment-start-skip "//+[ \t]*")
    (setq-local treesit-simple-indent-rules xdls-ts-mode--indent-rules)
    ;; Without this function, `treesit-language-at' can return
    ;; `markdown_inline' outside every doc comment, and the indentation then
    ;; looks up its rules under that language.
    (setq-local treesit-language-at-point-function (lambda (_) 'xdls))
    ;; With `electric-pair-local-mode', a RET between `{' and `}' puts the
    ;; `}' on a line of its own and indents the line between.  The pair
    ;; mode splits the pair by `electric-pair-open-newline-between-pairs', on
    ;; by default, and `xdls-ts-mode-newline' on RET and the indent rules
    ;; indent the lines.
    (require 'elec-pair)
    (electric-pair-local-mode 1)
    (treesit-major-mode-setup))))

;;; Comment continuation
;; RET, and the `o' and `O' of evil, continue a `//' or `///' comment line
;; (`docs/specs/editor-line-comments.md' §2).  On RET,
;; `default-indent-new-line' takes the leader from the line, and continues
;; a `///' line with `///' where `comment-start' is `// '.
;;
;; Deliberate: `o' and `O' insert the leader themselves, and do not call
;; `default-indent-new-line'.  On the empty line that `evil-open-below' or
;; `evil-open-above' opens, it finds no comment to continue.
;;
;; TODO: Continue a comment that follows code on its line.  Today RET, `o'
;; and `O' continue only a line that starts with a comment.

(defun xdls-ts-mode--current-comment-leader ()
  "Return the `///'/`//' leader of the current line — including any
leading indent and trailing whitespace — or nil if the line isn't a
line comment."
  (save-excursion
    (beginning-of-line)
    (when (looking-at "[ \t]*//+[ \t]*")
      (match-string 0))))

(defun xdls-ts-mode-evil-open-below (count)
  "Like `evil-open-below', but continue `///'/`//' comment lines.
Falls back to `evil-open-below' for COUNT > 1 (preserves evil's
count-driven insert-replay semantics)."
  (interactive "p")
  (let ((leader (and (= count 1) (xdls-ts-mode--current-comment-leader))))
    (if leader
        (progn
          (end-of-line)
          (newline)
          (insert leader)
          (evil-insert-state))
      (evil-open-below count))))

(defun xdls-ts-mode-evil-open-above (count)
  "Like `evil-open-above', but continue `///'/`//' comment lines.
Falls back to `evil-open-above' for COUNT > 1."
  (interactive "p")
  (let ((leader (and (= count 1) (xdls-ts-mode--current-comment-leader))))
    (if leader
        (progn
          (beginning-of-line)
          (insert leader "\n")
          (forward-line -1)
          (end-of-line)
          (evil-insert-state))
      (evil-open-above count))))

(defun xdls-ts-mode-newline ()
  "Smart newline. Continues `//'/`///' comment leaders, splits autopair'd
bracket pairs (via `electric-pair-mode'), and indents.

`default-indent-new-line' (the comment-aware variant we'd otherwise bind
directly) calls `newline' non-interactively, which skips
`post-self-insert-hook' — so `electric-pair-open-newline-between-pairs'
never fires and `{<RET>}' doesn't split into a multi-line block.
Dispatching by context fixes both: comment lines use
`default-indent-new-line' for leader continuation; everything else uses
`newline-and-indent', which calls `newline' interactively and lets
electric-pair split the pair across lines.

After a pair-split we re-indent the close-bracket line — electric-pair's
PSIF inserts the close bracket at column 0 without consulting
`indent-line-function', so the `]'/`}' would otherwise be left flush
left even though our indent rules want it aligned with its parent."
  (interactive)
  (cond
   ((xdls-ts-mode--current-comment-leader)
    (default-indent-new-line))
   (t
    (newline-and-indent)
    (save-excursion
      (forward-line 1)
      (when (looking-at "[ \t]*[]}]")
        (indent-according-to-mode))))))

(define-key xdls-ts-mode-map (kbd "RET") #'xdls-ts-mode-newline)

(with-eval-after-load 'evil
  (evil-define-key 'insert xdls-ts-mode-map (kbd "RET") #'xdls-ts-mode-newline)
  (evil-define-key 'normal xdls-ts-mode-map (kbd "o") #'xdls-ts-mode-evil-open-below)
  (evil-define-key 'normal xdls-ts-mode-map (kbd "O") #'xdls-ts-mode-evil-open-above))

;;;###autoload
(add-to-list 'auto-mode-alist '("\\.xdls\\'" . xdls-ts-mode))

(provide 'xdls-ts-mode)
;;; xdls-ts-mode.el ends here
