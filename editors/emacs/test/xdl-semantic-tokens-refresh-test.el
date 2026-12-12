;;; xdl-semantic-tokens-refresh-test.el --- Tests for the layer's refresh handler  -*- lexical-binding: t; -*-
;;
;;; Commentary:
;;
;; The tests of the answer of the layer to
;; `workspace/semanticTokens/refresh' (`xdl--refresh-semantic-tokens' in
;; `editors/emacs/spacemacs-layer/xdl/packages.el'), and of the
;; registration by `xdl-eglot-setup'.  Most of them are skipped without an
;; eglot that has semantic tokens, 1.20 or later as Emacs 31 bundles it.
;; From the repository root:
;;
;;   emacs -Q --batch -l editors/emacs/test/xdl-semantic-tokens-refresh-test.el \
;;         -f ert-run-tests-batch-and-exit
;;
;; The handler uses only public names of eglot.  To observe what the
;; handler does, the tests read and seed the private state of eglot
;; (`eglot--semtok-state', `eglot--cached-server', `eglot--managed-mode',
;; `eglot--capabilities').  A change of eglot can break them.
;;
;; A buffer gets the mode the handler checks only as the value of
;; `major-mode', since the tests load no grammar of the real modes.
;; `xdl-test--refresh' feeds a request to a server as the process filter of
;; jsonrpc does.  The dispatchers of `xdl-test--make-server' bind
;; `eglot--cached-server' as `eglot--connect' does.
;;
;;; Code:

(require 'ert)
(require 'cl-lib)
(require 'eglot)

(declare-function xdl-eglot-setup "packages")
(declare-function xdl--eglot-completion-at-point "packages")

(load (expand-file-name "../spacemacs-layer/xdl/packages.el"
                        (file-name-directory (or load-file-name buffer-file-name)))
      nil t)
(xdl-eglot-setup)

(defvar xdl-test--sent nil
  "The messages sent by a server since the last request was fed to it.")

(defun xdl-test--capture-send (_connection &rest args)
  "Record ARGS, a message about to be sent."
  (push args xdl-test--sent))

(advice-add 'jsonrpc-connection-send :before #'xdl-test--capture-send)

(defvar-local xdl-test--flushes nil
  "The regions `font-lock-flush' was asked to flush in this buffer.")

(defun xdl-test--make-server (class name)
  "A server of CLASS called NAME, over a process that discards its input."
  (let* ((spread (lambda (fn)
                   (lambda (server method params)
                     (let ((eglot--cached-server server))
                       (apply fn server method (append params nil))))))
         (process (make-process :name name
                                :command '("sh" "-c" "cat >/dev/null")
                                :connection-type 'pipe :noquery t))
         (server (make-instance
                  class :name name :process process
                  :notification-dispatcher (funcall spread #'eglot-handle-notification)
                  :request-dispatcher (funcall spread #'eglot-handle-request))))
    (setf (eglot--capabilities server)
          '(:semanticTokensProvider
            (:legend (:tokenTypes ["class"] :tokenModifiers []) :full t)))
    server))

(defun xdl-test--seeded-state ()
  "A semantic-token cache, as eglot keeps it after a response."
  (list :docver 3 :data [0 0 1 0 0] :dispatched t :resultId "r1"))

(defun xdl-test--buffer (name server semantic-tokens &optional mode)
  "A buffer called NAME managed by SERVER, with SEMANTIC-TOKENS on or off.
Its major mode is named MODE, `xdls-ts-mode' by default."
  (let ((buffer (generate-new-buffer name)))
    (with-current-buffer buffer
      (prog-mode)
      (setq-local major-mode (or mode 'xdls-ts-mode))
      (insert "/// See [Dependency].\nrecord Referring {\n  name: String\n}\n")
      (setq-local eglot--managed-mode t)
      (setq-local eglot--cached-server server)
      (when semantic-tokens (eglot-semantic-tokens-mode 1))
      (setq-local font-lock-mode t)
      (setq-local font-lock-fontified t)
      (setq-local font-lock-flush-function
                  (lambda (beg end) (push (cons beg end) xdl-test--flushes)))
      (setq eglot--semtok-state (xdl-test--seeded-state))
      (setq xdl-test--flushes nil))
    buffer))

(defun xdl-test--refresh (server id &optional params)
  "Feed SERVER a refresh request with ID and PARAMS; return its reply."
  (setq xdl-test--sent nil)
  (with-temp-buffer
    (jsonrpc-connection-receive
     server `(:jsonrpc "2.0" :id ,id :method "workspace/semanticTokens/refresh"
              ,@(when params (list :params params)))))
  (car xdl-test--sent))

(defun xdl-test--null-reply-p (reply)
  "Non-nil when REPLY is a successful reply with a null result."
  (and (plist-member reply :result)
       (null (plist-get reply :result))
       (not (plist-member reply :error))))

(defmacro xdl-test--with-buffers (bindings &rest body)
  "Bind BINDINGS like `let*', run BODY, then clean up what they made.
Every live buffer bound is killed, and every server's process deleted."
  (declare (indent 1))
  `(let* ,bindings
     (unwind-protect (progn ,@body)
       (dolist (value (list ,@(mapcar #'car bindings)))
         (cond ((and (bufferp value) (buffer-live-p value))
                (kill-buffer value))
               ((cl-typep value 'jsonrpc-process-connection)
                (delete-process (jsonrpc--process value))))))))

(ert-deftest xdl-refresh-resets-the-server-own-buffers-only ()
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "ours"))
       (other (xdl-test--make-server 'xdl-lsp-server "other"))
       (own (xdl-test--buffer "own" ours t))
       (foreign (xdl-test--buffer "foreign" other t))
       (mode-off (xdl-test--buffer "mode-off" ours nil)))
    (should (xdl-test--null-reply-p (xdl-test--refresh ours 1)))
    (with-current-buffer own
      (should (null eglot--semtok-state))
      (should eglot-semantic-tokens-mode)
      (should xdl-test--flushes))
    (dolist (buffer (list foreign mode-off))
      (with-current-buffer buffer
        (should (equal eglot--semtok-state (xdl-test--seeded-state)))
        (should (null xdl-test--flushes))))
    (with-current-buffer mode-off
      (should-not eglot-semantic-tokens-mode))))

(ert-deftest xdl-refresh-leaves-other-server-classes-to-eglot ()
  "Eglot's own handler, a no-op, still answers servers of other classes."
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((plain (xdl-test--make-server 'eglot-lsp-server "plain"))
       (buffer (xdl-test--buffer "plain" plain t)))
    (should (xdl-test--null-reply-p (xdl-test--refresh plain 2)))
    (with-current-buffer buffer
      (should (equal eglot--semtok-state (xdl-test--seeded-state))))))

(ert-deftest xdl-refresh-flushes-a-narrowed-buffer-whole ()
  "Text outside a narrowing must not keep its old semantic faces."
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "narrowing"))
       (buffer (xdl-test--buffer "narrowed" ours t)))
    (with-current-buffer buffer
      (goto-char (point-min))
      (forward-line 1)
      (narrow-to-region (point) (line-end-position)))
    (should (xdl-test--null-reply-p (xdl-test--refresh ours 3)))
    (with-current-buffer buffer
      (should (member (cons 1 (1+ (buffer-size))) xdl-test--flushes))
      (should (buffer-narrowed-p)))))

(ert-deftest xdl-refresh-survives-a-buffer-killed-during-the-loop ()
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "killing"))
       (first (xdl-test--buffer "first" ours t))
       (second (xdl-test--buffer "second" ours t)))
    (let ((kill-the-other (lambda ()
                            (dolist (buffer (list first second))
                              (unless (or (eq buffer (current-buffer))
                                          (not (buffer-live-p buffer)))
                                (kill-buffer buffer))))))
      (add-hook 'eglot-semantic-tokens-mode-hook kill-the-other)
      (unwind-protect
          (should (xdl-test--null-reply-p (xdl-test--refresh ours 4)))
        (remove-hook 'eglot-semantic-tokens-mode-hook kill-the-other)))))

(ert-deftest xdl-refresh-ignores-params ()
  "The protocol defines no params, and a request carrying some still succeeds."
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "params")))
    (should (xdl-test--null-reply-p (xdl-test--refresh ours 5 '(:unexpected t))))))

(ert-deftest xdl-refresh-is-a-no-op-without-semantic-tokens ()
  "Without `eglot-semantic-tokens-mode' (eglot before 1.20) nothing is done.
Not even an error is reported, for a buffer the handler would refresh."
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "old"))
       (buffer (xdl-test--buffer "old" ours nil))
       (bound (boundp 'eglot-semantic-tokens-mode))
       (value (and bound (default-value 'eglot-semantic-tokens-mode)))
       (function (and (fboundp 'eglot-semantic-tokens-mode)
                      (symbol-function 'eglot-semantic-tokens-mode)))
       (messages nil))
    (unwind-protect
        (cl-letf (((symbol-function 'message)
                   (lambda (format &rest args)
                     (push (apply #'format-message format args) messages))))
          (makunbound 'eglot-semantic-tokens-mode)
          (fmakunbound 'eglot-semantic-tokens-mode)
          (should (xdl-test--null-reply-p (xdl-test--refresh ours 6))))
      (when bound (set-default 'eglot-semantic-tokens-mode value))
      (when function (fset 'eglot-semantic-tokens-mode function)))
    (should (null messages))
    (with-current-buffer buffer
      (should (equal eglot--semtok-state (xdl-test--seeded-state)))
      (should (null xdl-test--flushes)))))

(ert-deftest xdl-refresh-leaves-configuration-buffers-alone ()
  "Configuration tokens do not depend on the schemas a refresh is sent for."
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "configs"))
       (config (xdl-test--buffer "config" ours t 'xdl-ts-mode)))
    (should (xdl-test--null-reply-p (xdl-test--refresh ours 7)))
    (with-current-buffer config
      (should (equal eglot--semtok-state (xdl-test--seeded-state)))
      (should (null xdl-test--flushes)))))

(ert-deftest xdl-refresh-asks-an-unmanaged-buffer-nothing ()
  "A buffer with the mode on but not managed is never asked for its server.
Asking would cache SERVER there, through the dispatcher's binding."
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "unmanaged"))
       (unmanaged (with-current-buffer (generate-new-buffer "unmanaged")
                    (prog-mode)
                    (setq-local major-mode 'xdls-ts-mode)
                    (setq-local eglot-semantic-tokens-mode t)
                    (current-buffer))))
    (should (xdl-test--null-reply-p (xdl-test--refresh ours 8)))
    (with-current-buffer unmanaged
      (should-not (local-variable-p 'eglot--cached-server)))))

(ert-deftest xdl-refresh-continues-past-a-failing-buffer ()
  "An error in one buffer is reported, and the other buffers are refreshed."
  (skip-unless (fboundp 'eglot-semantic-tokens-mode))
  (xdl-test--with-buffers
      ((ours (xdl-test--make-server 'xdl-lsp-server "failing"))
       (first (xdl-test--buffer "first" ours t))
       (second (xdl-test--buffer "second" ours t))
       (failed nil)
       (fail-once (lambda ()
                    (unless failed
                      (setq failed t)
                      (error "A failing mode hook"))))
       (messages nil))
    (add-hook 'eglot-semantic-tokens-mode-hook fail-once)
    (unwind-protect
        (cl-letf (((symbol-function 'message)
                   (lambda (format &rest args)
                     (push (apply #'format-message format args) messages))))
          (should (xdl-test--null-reply-p (xdl-test--refresh ours 9))))
      (remove-hook 'eglot-semantic-tokens-mode-hook fail-once))
    (should failed)
    (should (equal messages
                   '("xdl: semantic tokens refresh failed: (error \"A failing mode hook\")")))
    (dolist (buffer (list first second))
      (with-current-buffer buffer
        (should (null eglot--semtok-state))))))

(ert-deftest xdl-setup-registers-the-class-once ()
  (xdl-eglot-setup)
  (should (= 1 (cl-count '((xdls-ts-mode xdl-ts-mode) . xdl-lsp-contact)
                         eglot-server-programs :test #'equal)))
  (should (child-of-class-p 'xdl-lsp-server 'eglot-lsp-server))
  (should (advice-member-p #'xdl--eglot-completion-at-point 'eglot-completion-at-point)))

(provide 'xdl-semantic-tokens-refresh-test)
;;; xdl-semantic-tokens-refresh-test.el ends here
