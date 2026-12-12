;;; xdl-ts-mode.el --- Major mode for the XDL configuration language via tree-sitter -*- lexical-binding: t; -*-
;;
;; URL: https://github.com/gradle/xdl
;; Keywords: languages
;; Package-Requires: ((emacs "29.1"))
;;
;;; Commentary:
;;
;; The tree-sitter major mode of the XDL configuration language (`.xdl').
;; Its font-lock rules follow
;; `tree-sitter/tree-sitter-xdl/queries/highlights.scm' with the faces of
;; Emacs, and leave out the `@namespace' captures of the query.
;;
;;; Code:

(require 'treesit)

(defvar xdl-ts-mode--this-file
  (or load-file-name buffer-file-name)
  "Absolute path of this file, captured at load time.")

;; The rebuild task of the grammar writes the library at this path, with
;; the suffix `.so' on every platform (see `registerRebuildGrammarTask' in
;; `tree-sitter/build.gradle.kts').
(defvar xdl-ts-mode--grammar-source
  (when xdl-ts-mode--this-file
    (expand-file-name "../../../../../../tree-sitter/tree-sitter-xdl/xdl.so"
                      (file-name-directory xdl-ts-mode--this-file)))
  "Path to the compiled xdl tree-sitter grammar in the source repo.")

(defun xdl-ts-mode--ensure-grammar-link ()
  "Symlink the compiled grammar into Emacs's tree-sitter dir.
Creates `libtree-sitter-xdl.so' in the `tree-sitter/' directory of
`user-emacs-directory' (such as `~/.emacs.d/tree-sitter/'), pointing at
the .so built under the source repo.  Idempotent; silent if the
source is missing (i.e., the grammar hasn't been built yet)."
  (when (and xdl-ts-mode--grammar-source
             (file-exists-p xdl-ts-mode--grammar-source))
    (let* ((dir (expand-file-name "tree-sitter/" user-emacs-directory))
           (target (expand-file-name "libtree-sitter-xdl.so" dir)))
      (unless (file-exists-p target)
        (make-directory dir t)
        (make-symbolic-link xdl-ts-mode--grammar-source target t)))))

;; TODO: Link a grammar that is built after this file is loaded.  Today
;; only the load of this file makes the link, so the mode reports a missing
;; grammar until the file is loaded again, as at a restart of Emacs.
(xdl-ts-mode--ensure-grammar-link)

(defcustom xdl-ts-mode-indent-offset 2
  "Number of columns for each indent level in `xdl-ts-mode'."
  :type 'integer
  :group 'xdl)

;; See `xdls-ts-mode--indent-rules' for the order of the rules.
(defvar xdl-ts-mode--indent-rules
  `((xdl
     ((parent-is "source_file") column-0 0)
     ((node-is "}") parent-bol 0)
     ((node-is "]") parent-bol 0)
     ((parent-is "named_block") parent-bol xdl-ts-mode-indent-offset)
     ((parent-is "anonymous_block") parent-bol xdl-ts-mode-indent-offset)
     ((parent-is "list_value") parent-bol xdl-ts-mode-indent-offset)
     ((parent-is "map_value") parent-bol xdl-ts-mode-indent-offset)
     (no-node parent-bol 0)))
  "Tree-sitter indent rules for `xdl-ts-mode'.")

(defvar xdl-ts-mode--syntax-table
  (let ((table (make-syntax-table)))
    (modify-syntax-entry ?/  ". 12" table)
    (modify-syntax-entry ?\n ">"    table)
    (modify-syntax-entry ?{  "(}"   table)
    (modify-syntax-entry ?}  "){"   table)
    (modify-syntax-entry ?\[ "(]"   table)
    (modify-syntax-entry ?\] ")["   table)
    (modify-syntax-entry ?\" "\""   table)
    (modify-syntax-entry ?_  "_"    table)
    (modify-syntax-entry ?-  "_"    table)
    table)
  "Syntax table for `xdl-ts-mode'. XDL identifiers allow internal `-'.")

(defvar xdl-ts-mode--font-lock-settings
  (treesit-font-lock-rules
   :language 'xdl
   :feature 'comment
   '((line_comment) @font-lock-comment-face
     (doc_comment)  @font-lock-doc-face)

   ;; TODO: Give `raw_string_literal' the string face too
   ;; (`README.md', "Raw Strings").  Today no rule names it, and a raw
   ;; string has no face.
   :language 'xdl
   :feature 'string
   '((string_literal)  @font-lock-string-face
     (escape_sequence) @font-lock-escape-face
     (symbol_literal)  @font-lock-string-face)

   :language 'xdl
   :feature 'constant
   '((bool_literal) @font-lock-constant-face)

   :language 'xdl
   :feature 'number
   '((int_literal)   @font-lock-number-face
     (float_literal) @font-lock-number-face)

   :language 'xdl
   :feature 'type
   ;; A `named_block' at a value position is a typed record, whose head
   ;; takes the type face.  Each segment of a qualified component takes it,
   ;; as each segment of a `type_ref' does in `xdls-ts-mode'.
   '((property_assignment value: (named_block name: (scope_expr [(identifier) @font-lock-type-face (qualified_name (identifier) @font-lock-type-face)])))
     (map_entry (named_block name: (scope_expr [(identifier) @font-lock-type-face (qualified_name (identifier) @font-lock-type-face)])))
     (list_value (named_block name: (scope_expr [(identifier) @font-lock-type-face (qualified_name (identifier) @font-lock-type-face)]))))

   :language 'xdl
   :feature 'definition
   '((source_file (named_block name: (scope_expr [(identifier) @font-lock-variable-name-face (qualified_name (identifier) @font-lock-variable-name-face)])))
     (property_assignment name: (identifier) @font-lock-property-name-face)
     (identifier_value (identifier) @font-lock-property-name-face))

   :language 'xdl
   :feature 'bracket
   '(["{" "}" "[" "]"] @font-lock-bracket-face)

   :language 'xdl
   :feature 'delimiter
   '([":" "," "."] @font-lock-delimiter-face))
  "Tree-sitter font-lock settings for `xdl-ts-mode'.")

;;;###autoload
(define-derived-mode xdl-ts-mode prog-mode "XDL"
  "Major mode for editing XDL (configuration language) files, using tree-sitter."
  :syntax-table xdl-ts-mode--syntax-table
  (cond
   ((not (treesit-available-p))
    (error "Emacs was built without tree-sitter support"))
   ((not (treesit-ready-p 'xdl))
    (error "xdl tree-sitter grammar not found.  Run `./gradlew :tree-sitter:rebuildXdlGrammar` and reload"))
   (t
    (treesit-parser-create 'xdl)
    (setq-local treesit-font-lock-settings xdl-ts-mode--font-lock-settings)
    (setq-local treesit-font-lock-feature-list
                '((comment string)
                  (keyword type definition)
                  (constant number)
                  (bracket delimiter)))
    ;; TODO: Toggle a `///' line as content, and a `////' line by its first two
    ;; slashes, as `docs/specs/editor-line-comments.md' §1 says.  Today
    ;; `comment-start-skip' takes the whole run of slashes, so `comment-line'
    ;; turns `/// doc' into `doc' and `//// x' into `x'.
    (setq-local comment-start "// ")
    (setq-local comment-end   "")
    (setq-local comment-start-skip "//+[ \t]*")
    (setq-local treesit-simple-indent-rules xdl-ts-mode--indent-rules)
    ;; A RET between a pair of brackets splits the pair over lines, as in
    ;; `xdls-ts-mode'.
    (require 'elec-pair)
    (electric-pair-local-mode 1)
    (treesit-major-mode-setup))))

;; TODO: Continue a `//' or `///' comment line on RET
;; (`docs/specs/editor-line-comments.md' §2).  Today this mode continues no
;; comment.
(defun xdl-ts-mode-newline ()
  "Smart newline. Splits autopair'd bracket pairs and indents.
Mirrors `xdls-ts-mode-newline' but without comment-leader continuation
\(xdl gained `///' doc comments in the doc-comments arc; porting the
xdls continuation behavior is a recorded follow-up, not yet done here).
Re-indents the close-bracket line after a pair-split (electric-pair's
PSIF inserts it at column 0)."
  (interactive)
  (newline-and-indent)
  (save-excursion
    (forward-line 1)
    (when (looking-at "[ \t]*[]}]")
      (indent-according-to-mode))))

(define-key xdl-ts-mode-map (kbd "RET") #'xdl-ts-mode-newline)

(with-eval-after-load 'evil
  (evil-define-key 'insert xdl-ts-mode-map (kbd "RET") #'xdl-ts-mode-newline))

;;;###autoload
(add-to-list 'auto-mode-alist '("\\.xdl\\'" . xdl-ts-mode))

(provide 'xdl-ts-mode)
;;; xdl-ts-mode.el ends here
