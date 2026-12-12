;;; packages.el --- Packages of the `xdl' layer for Spacemacs.  -*- lexical-binding: t; -*-
;;
;; Author: XDL contributors
;; URL: https://github.com/gradle/xdl
;;
;;; Commentary:
;;
;; The packages of the `xdl' layer of Spacemacs.  The layer declares the
;; modes `xdls-ts-mode' and `xdl-ts-mode' as local packages, from its
;; `local/' directory.  It starts `xdl-lsp' in both modes with eglot, with
;; the program that `xdl-lsp-discovery.el' finds, and adds to eglot what
;; `xdl-lsp' uses and eglot lacks:
;;
;; - the commands `xdl-explain-value' and `xdl-show-effective-definition',
;;   over the server's commands `xdl.explainValue' and
;;   `xdl.showEffectiveDefinition';
;; - the client action that re-opens the completion popup
;;   (`xdl-trigger-suggest-command');
;; - an answer to the request `workspace/semanticTokens/refresh', which
;;   eglot ignores.
;;
;; The file loads without Spacemacs and without eglot, and defers the
;; parts that call eglot until eglot loads.  In plain Emacs, a user loads
;; this file, calls `xdl-eglot-setup', and adds `xdl-lsp-ensure' to the
;; hooks of the two modes.
;;
;;; Code:

(require 'project)
(require 'xdl-lsp-discovery
         (expand-file-name "xdl-lsp-discovery.el"
                           (file-name-directory (or load-file-name buffer-file-name))))

(declare-function eglot--connect "eglot")
(declare-function eglot--guess-contact "eglot")
(declare-function eglot--current-server-or-lose "eglot")
(declare-function eglot--path-to-uri "eglot")
(declare-function eglot--pos-to-lsp-position "eglot")
(declare-function eglot-current-server "eglot")
(declare-function eglot-execute "eglot")
(declare-function eglot-execute-command "eglot")
(declare-function eglot-managed-p "eglot")
(declare-function eglot-semantic-tokens-mode "eglot")
(declare-function company-manual-begin "company")
(declare-function company-post-command "company")

(defvar eglot-server-programs)
(defvar eglot-lsp-context)

(defun xdl--eglot-execute (command args)
  "Invoke xdl-lsp COMMAND with flat argument list ARGS via eglot.
`eglot-execute' replaced the older `eglot-execute-command' in Eglot
1.17 / Emacs 30.1; this layer targets Emacs 29+, so fall back to the
older function when the newer one isn't around."
  (let ((server (eglot--current-server-or-lose))
        (arguments (vconcat args)))
    (if (fboundp 'eglot-execute)
        (eglot-execute server (list :command command :arguments arguments))
      (with-no-warnings
        (eglot-execute-command server command arguments)))))

(defun xdl-explain-value ()
  "Explain the composed value at point.
Calls the `xdl-lsp' server's `xdl.explainValue' command.  The server
renders the property's instance + environment lens to a scratch file under
`.gradle/xdl/lsp/explain/' and requests `window/showDocument', which
eglot opens with no further setup."
  (interactive)
  (let ((pos (eglot--pos-to-lsp-position)))
    (xdl--eglot-execute "xdl.explainValue"
                          (list (eglot--path-to-uri (buffer-file-name))
                                (plist-get pos :line)
                                (plist-get pos :character)))))

(defun xdl-show-effective-definition ()
  "Show this buffer's whole effective definition.
Calls the `xdl-lsp' server's `xdl.showEffectiveDefinition' command,
delivered the same way as `xdl-explain-value'."
  (interactive)
  (xdl--eglot-execute "xdl.showEffectiveDefinition"
                        (list (eglot--path-to-uri (buffer-file-name)))))

(defconst xdl-trigger-suggest-command "editor.action.triggerSuggest"
  "Client action id `xdl-lsp' puts on a union-typed property's item.
It also puts it on a package segment's item.  Accepting the property's
item inserts the property name and leaves the value to
a second completion round, which offers one entry per union branch.  The
id names an editor action, not a server command: the client runs it.")

(defun xdl--own-buffer-p ()
  "Non-nil when the current buffer is in one of this layer's modes."
  (or (derived-mode-p 'xdl-ts-mode)
      (derived-mode-p 'xdls-ts-mode)))

(defun xdl--trigger-suggest ()
  "Re-open the completion popup at point.
Prefers company where it is on: the value position has an empty prefix,
which `company-manual-begin' completes regardless of
`company-minimum-prefix-length'.  Timers run outside the command loop,
so company's own `post-command-hook' entry never fires and the popup is
drawn here instead.  Everything else goes through `completion-at-point',
which is what corfu and the default UI listen to."
  (if (and (bound-and-true-p company-mode)
           (fboundp 'company-manual-begin)
           (fboundp 'company-post-command))
      (let ((this-command 'company-idle-begin))
        (when (company-manual-begin)
          (company-post-command)))
    (completion-at-point)))

(defun xdl--triggers-suggest-p (proxy)
  "Non-nil when completion candidate PROXY carries the re-trigger action.
PROXY is eglot's candidate string and the server's item rides on it as a
text property, absent when the candidate came from the *Completions*
buffer."
  (let ((item (get-text-property 0 'eglot--lsp-item proxy)))
    (and item
         (equal (plist-get (plist-get item :command) :command)
                xdl-trigger-suggest-command))))

(defun xdl--wrap-capf-exit-function (exit-function)
  "Return EXIT-FUNCTION extended with the completion re-trigger."
  (lambda (proxy status)
    (when exit-function
      (funcall exit-function proxy status))
    (when (and (memq status '(finished exact))
               (xdl--own-buffer-p)
               (xdl--triggers-suggest-p proxy))
      (let ((buffer (current-buffer)))
        ;; Company and corfu end their handling of the exit after this
        ;; function returns, and would close a popup opened inside it.
        (run-at-time 0 nil
                     (lambda ()
                       (when (eq buffer (current-buffer))
                         (xdl--trigger-suggest))))))))

(defun xdl--eglot-completion-at-point (capf-function &rest args)
  "Call CAPF-FUNCTION with ARGS, honoring `xdl-trigger-suggest-command'.
Eglot applies a completion item's edit and stops there, so the layer runs
the action itself, from the capf's `:exit-function'."
  (let ((capf (apply capf-function args)))
    (if (and (consp capf) (consp (cdr capf)) (consp (cddr capf)))
        (let ((props (copy-sequence (nthcdr 3 capf))))
          (append (list (nth 0 capf) (nth 1 capf) (nth 2 capf))
                  (plist-put props :exit-function
                             (xdl--wrap-capf-exit-function
                              (plist-get props :exit-function)))))
      capf)))

(defun xdl-eglot-setup-completion-trigger ()
  "Teach eglot to honor `xdl-trigger-suggest-command'.
Idempotent: advising twice with the same function is a no-op, so
re-loading the layer costs nothing."
  (advice-add 'eglot-completion-at-point
              :around #'xdl--eglot-completion-at-point))

(defun xdl--refresh-semantic-tokens (server)
  "Request fresh semantic tokens in every schema buffer highlighted by SERVER.
A buffer qualifies when it is in `xdls-ts-mode', managed by eglot for
SERVER, and `eglot-semantic-tokens-mode' is on in it.  A configuration
buffer is left alone: its tokens do not depend on the schemas, which
are what a refresh is sent for.  When that mode is turned on
again, the tokens cached by eglot for the buffer are discarded and
font-lock is flushed, so the tokens are requested again at the next
fontification.  A bare `font-lock-flush' is not enough: the cached
tokens are reused by eglot for as long as the document version is
unchanged, and that version is not bumped by a change to another file.

We rely on one eglot behavior that is not a documented contract: the
mode body is run on every call, including when the mode is already on,
and the cached tokens are reset there (eglot 1.24, Emacs 31.1).  Eglot
relies on it too: the mode is turned on again in the same way after a
revert, in `eglot--after-revert-hook'.  If the tokens are ever no
longer reset there, call the mode with -1 and then 1 instead.  The
mode hooks are run again on each refresh.

The buffer is widened first, since only the accessible portion is
flushed by `font-lock-flush'.  A buffer killed during the loop, for
example by a mode hook, is skipped, and an error in one buffer, for
example from a mode hook, is reported without stopping the others.

With an eglot older than 1.20, which has no semantic tokens, the mode's
variable is unbound, so no buffer qualifies and nothing is done."
  (dolist (buffer (buffer-list))
    (when (buffer-live-p buffer)
      (with-current-buffer buffer
        ;; Eglot dispatches a server request from a temporary buffer, and
        ;; binds the default value of `eglot--cached-server' to SERVER
        ;; there.  In a buffer with no local value, `eglot-current-server'
        ;; would return SERVER and cache it in the buffer.  This test calls
        ;; `eglot-current-server' only after `eglot-managed-p', since a
        ;; managed buffer always has a local value.
        (when (and (derived-mode-p 'xdls-ts-mode)
                   (bound-and-true-p eglot-semantic-tokens-mode)
                   (eglot-managed-p)
                   (eq (eglot-current-server) server))
          (with-demoted-errors "xdl: semantic tokens refresh failed: %S"
            (save-restriction
              (widen)
              (eglot-semantic-tokens-mode 1))))))))

(with-eval-after-load 'eglot
  ;; The byte compiler reads no definition below the top level.  In an
  ;; Emacs that has loaded eieio, it would report the predicate
  ;; `xdl-lsp-server--eieio-childp', which `defclass' defines here, as an
  ;; unknown function.
  ;;
  ;; TODO: Make the byte compile of this file correct in an Emacs that has
  ;; not loaded eieio.  Today it compiles the `defclass' as the call of a
  ;; function, and the compiled file signals `void-variable' when eglot
  ;; loads.
  (with-no-warnings
    (defclass xdl-lsp-server (eglot-lsp-server) ()
      :documentation "Eglot connection to `xdl-lsp'.
The server is registered under this class by `xdl-eglot-setup', so a
method specialized on it, such as `eglot-initialization-options' in
your own configuration, is used for `xdl-lsp' alone."))

  ;; Eglot advertises `workspace.semanticTokens.refreshSupport'.  Its own
  ;; method for the request does nothing, since clangd and Lean abuse the
  ;; request, as a comment at that method in `eglot.el' says.  `xdl-lsp'
  ;; sends the request after a rebuild of the schemas
  ;; (`docs/specs/language-server.md' §3.6).  This method is more specific
  ;; than eglot's on its server argument, and answers in its place for the
  ;; class `xdl-lsp-server'.
  ;;
  ;; TODO: Remove this method when eglot answers the request itself.
  (cl-defmethod eglot-handle-request
    ((server xdl-lsp-server) (_method (eql workspace/semanticTokens/refresh))
     &rest _params)
    "Re-request semantic tokens in the buffers highlighted by SERVER.
The request has no params in the protocol; any are ignored.  The reply
is null, as required by the protocol."
    (xdl--refresh-semantic-tokens server)
    nil))

(defvar-local xdl-lsp--found nil
  "The result of `xdl-lsp-discovery-find' that the next connection takes.")

(defvar xdl-lsp--waiting (make-hash-table :test #'equal)
  "The buffers that wait for the program of their root, by root.")

(defvar xdl-lsp--reported (make-hash-table :test #'equal)
  "The roots whose error of `xdl-lsp-discovery-find' was shown.")

(defun xdl-lsp--root ()
  "Return the root of the server of the current buffer, by the rule of eglot."
  (let* ((eglot-lsp-context t)
         (project (project-current)))
    (directory-file-name
     (expand-file-name (if project (project-root project) default-directory)))))

(defun xdl-lsp--connect ()
  "Connect the current buffer to a new server of its project now.
`eglot-ensure' connects at the end of the next command in the buffer."
  ;; Deliberate: the private `eglot--connect', and not `eglot-ensure'; see
  ;; `docs/specs/server-discovery.md' §4.
  (if (and (fboundp 'eglot--connect) (fboundp 'eglot--guess-contact))
      (condition-case-unless-debug oops
          (apply #'eglot--connect (eglot--guess-contact))
        (error (message "xdl-lsp: %s" (error-message-string oops))))
    (eglot-ensure)))

(defun xdl-lsp--found (root result synchronous)
  "Start the server of ROOT with RESULT, for the first buffer that waits.
SYNCHRONOUS is non-nil when RESULT came before the mode hook returned."
  (let ((buffers (reverse (gethash root xdl-lsp--waiting))))
    (remhash root xdl-lsp--waiting)
    (if (plist-get result :error)
        (unless (gethash root xdl-lsp--reported)
          (puthash root t xdl-lsp--reported)
          (message "xdl-lsp: %s" (plist-get result :error)))
      (when-let ((buffer (seq-find #'buffer-live-p buffers)))
        (with-current-buffer buffer
          (setq xdl-lsp--found result)
          (if synchronous (eglot-ensure) (xdl-lsp--connect)))))))

(defun xdl-lsp-ensure ()
  "Start `xdl-lsp' with eglot for the current buffer.
The program is found by `xdl-lsp-discovery-find', with no wait, and
the server starts when it is found.  A buffer of a project whose
server runs joins it, and one whose server is being found waits for
it."
  (when buffer-file-name
    (require 'eglot)
    (let ((root (xdl-lsp--root))
          (synchronous t))
      (cond
       ((eglot-current-server) nil)
       ((gethash root xdl-lsp--waiting)
        (push (current-buffer) (gethash root xdl-lsp--waiting)))
       (t
        (puthash root (list (current-buffer)) xdl-lsp--waiting)
        (xdl-lsp-discovery-find
         root (lambda (result) (xdl-lsp--found root result synchronous)))
        (setq synchronous nil))))))

(defun xdl-lsp-contact (_interactive project)
  "The contact of `xdl-lsp' for PROJECT in `eglot-server-programs'."
  ;; `xdl-lsp--found' comes before `xdl-lsp-discovery-known'.  After a
  ;; failure of the wrapper, `xdl-lsp-discovery-known' gives nil, since the
  ;; cache keeps no failure.  Only `xdl-lsp--found' then holds the fallback
  ;; that the find took.
  (let ((result (or (prog1 xdl-lsp--found (setq xdl-lsp--found nil))
                    (xdl-lsp-discovery-known
                     (directory-file-name (expand-file-name (project-root project)))))))
    (cond
     ((null result)
      (xdl-lsp-ensure)
      (user-error "The xdl-lsp server starts when the build's Gradle answers"))
     ((plist-get result :error)
      (user-error "%s" (plist-get result :error)))
     (t (cons 'xdl-lsp-server (plist-get result :command))))))

(defun xdl-eglot-setup ()
  "Register `xdl-lsp' with eglot and install the layer's eglot glue.
The server is registered for `xdls-ts-mode' and `xdl-ts-mode' under
the `xdl-lsp-server' class, with the contact `xdl-lsp-contact', and
`xdl-eglot-setup-completion-trigger' is called.  Safe to call before
eglot is loaded: the work is then deferred until it is.  Idempotent."
  (with-eval-after-load 'eglot
    (add-to-list 'eglot-server-programs
                 '((xdls-ts-mode xdl-ts-mode) . xdl-lsp-contact))
    (xdl-eglot-setup-completion-trigger)))

;; TODO: Give `xdls-ts-mode' and `xdl-ts-mode' entries in the
;; `treesit-fold-range-alist' of treesit-fold.  Today treesit-fold folds
;; nothing in their buffers, since it reads that list and not the
;; `folds.scm' queries of the grammars.
(defconst xdl-packages
  '((xdls-ts-mode :location local)
    (xdl-ts-mode :location local)
    (eglot :location built-in)))

(defun xdl/init-xdls-ts-mode ()
  (use-package xdls-ts-mode
    :mode "\\.xdls\\'"))

(defun xdl/init-xdl-ts-mode ()
  (use-package xdl-ts-mode
    :mode "\\.xdl\\'"))

(defun xdl/post-init-eglot ()
  (xdl-eglot-setup)
  (add-hook 'xdls-ts-mode-hook #'xdl-lsp-ensure)
  (add-hook 'xdl-ts-mode-hook #'xdl-lsp-ensure))

;;; packages.el ends here
