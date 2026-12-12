;;; xdl-lsp-discovery.el --- Find the xdl-lsp program of a root  -*- lexical-binding: t; -*-
;;
;; Author: XDL contributors
;; URL: https://github.com/gradle/xdl
;;
;;; Commentary:
;;
;; The discovery of the `xdl-lsp' program that serves a root, by the rule
;; of `docs/specs/server-discovery.md'.  The file needs no eglot.
;;
;;; Code:

(require 'cl-lib)
(require 'seq)
(require 'subr-x)

(defgroup xdl-lsp nil
  "The language server of the XDL languages."
  :group 'tools
  :prefix "xdl-lsp-")

(defcustom xdl-lsp-program nil
  "The `xdl-lsp' program to start, or nil to find it.
When nil, the server of the build's Gradle is started, which
`./gradlew --quiet --print-tools-path' names, and else `xdl-lsp' on
the variable `exec-path'.  A list is a program and its arguments."
  :type '(choice (const :tag "Find it" nil)
                 (file :tag "Program")
                 (repeat :tag "Program and arguments" string)))

(defcustom xdl-lsp-gradlew 'ask
  "Whether to run the Gradle wrapper of a build to find its XDL tools.
The wrapper runs code of the build: the script, and the Gradle
distribution that its properties name.  `ask' asks once for each
wrapper location and keeps the answer in
`xdl-lsp-gradlew-answers-file', unless `trusted-content' (Emacs 30)
covers the wrapper.  `always' runs every wrapper, and `never' none."
  :type '(choice (const :tag "Ask once for each wrapper" ask)
                 (const :tag "Always run the wrapper" always)
                 (const :tag "Never run the wrapper" never)))

(defcustom xdl-lsp-gradlew-answers-file (locate-user-emacs-file "xdl-lsp-gradlew.eld")
  "The file that keeps the answers to the question of `xdl-lsp-gradlew'.
It holds an alist from the directory of a wrapper to `allow' or
`deny'.  Delete an entry to be asked again."
  :type 'file)

(defconst xdl-lsp-discovery--unknown-option
  "Unknown command-line option '--print-tools-path'"
  "What an older Gradle prints on standard error for the option.")

(defconst xdl-lsp-discovery--no-tools-directory "has no 'tools' directory"
  "What a Gradle with no tools prints on standard error for the option.")

(defvar xdl-lsp-discovery--answers (make-hash-table :test #'equal)
  "The answers of the wrappers, by `xdl-lsp-discovery-cache-key'.")

(defvar xdl-lsp-discovery--runs (make-hash-table :test #'equal)
  "The callbacks that wait for a run of a wrapper, by its cache key.")

(defvar xdl-lsp-discovery--session (make-hash-table :test #'equal)
  "The answers to the question of `xdl-lsp-gradlew' in this session.")

(defun xdl-lsp-discovery-reset ()
  "Forget the answers of this session, and keep those of the file."
  (clrhash xdl-lsp-discovery--answers)
  (clrhash xdl-lsp-discovery--runs)
  (clrhash xdl-lsp-discovery--session))

(defun xdl-lsp-discovery--windows-p ()
  "Non-nil on Windows."
  (memq system-type '(windows-nt ms-dos)))

(defun xdl-lsp-discovery-wrapper-name ()
  "The file name of the Gradle wrapper script."
  (if (xdl-lsp-discovery--windows-p) "gradlew.bat" "gradlew"))

(defun xdl-lsp-discovery-server-name ()
  "The file name of the server's launcher under the tools directory."
  (if (xdl-lsp-discovery--windows-p) "xdl-lsp.bat" "xdl-lsp"))

(defun xdl-lsp-discovery--message-asking (dir)
  "The line about a run of the wrapper of DIR."
  (format "Asking the Gradle of %s for its XDL tools (gradlew --quiet --print-tools-path). A first run may download the Gradle distribution." dir))

(defun xdl-lsp-discovery--message-no-tools (dir)
  "The line about the Gradle of DIR when it has no XDL tools."
  (format "The Gradle of the build in %s has no XDL tools. A Gradle with XDL support is needed for the Gradle-specific features." dir))

(defun xdl-lsp-discovery--message-none ()
  "The error when no server is found."
  "No xdl-lsp language server found. Use a Gradle with XDL support in the build, put xdl-lsp on PATH, or set `xdl-lsp-program' to the server program.")

(defun xdl-lsp-discovery--program-p (file)
  "Non-nil when FILE is a program that can run."
  (and (file-regular-p file)
       (or (xdl-lsp-discovery--windows-p) (file-executable-p file))))

(defun xdl-lsp-discovery-find-wrapper (root)
  "Return the nearest directory at or above ROOT with a Gradle wrapper, or nil.
The result has no trailing slash."
  (when-let ((dir (locate-dominating-file (expand-file-name root)
                                          (xdl-lsp-discovery-wrapper-name))))
    (directory-file-name (expand-file-name dir))))

;; TODO: Read the file as `java.util.Properties' reads it
;; (`docs/specs/server-discovery.md' §1.3).  Today this function takes the
;; first `distributionUrl', not the last, and requires a `=' or a `:'
;; after the key.  It reads `\t' and `\uXXXX' as `t' and `uXXXX', and
;; joins no continued line.
(defun xdl-lsp-discovery-distribution-url (dir)
  "The `distributionUrl' of the wrapper properties of DIR, or nil."
  (let ((file (expand-file-name "gradle/wrapper/gradle-wrapper.properties" dir)))
    (when (file-readable-p file)
      (with-temp-buffer
        (insert-file-contents file)
        (goto-char (point-min))
        (when (re-search-forward
               "^[ \t]*distributionUrl[ \t]*[=:][ \t]*\\(.*?\\)[ \t\r]*$" nil t)
          (replace-regexp-in-string "\\\\\\(.\\)" "\\1" (match-string 1) t))))))

(defun xdl-lsp-discovery-cache-key (dir)
  "The key of the answer of the wrapper of DIR in the cache of the session."
  (let ((url (xdl-lsp-discovery-distribution-url dir)))
    (cond ((null url) (concat "wrapper:" dir))
          ((string-match-p "\\`[A-Za-z][A-Za-z0-9+.-]*:" url) url)
          (t (concat dir "|" url)))))

(defun xdl-lsp-discovery--last-line (text)
  "The last line of TEXT that is not blank, trimmed, or nil."
  (car (last (seq-remove #'string-empty-p
                         (mapcar #'string-trim (split-string (or text "") "[\r\n]+"))))))

(defun xdl-lsp-discovery-classify (code stdout stderr)
  "The answer of a run that exited with CODE and printed STDOUT and STDERR.
A plist with `:program', `:no-tools' or `:failure'."
  (cond
   ((eql code 0)
    (let* ((tools (xdl-lsp-discovery--last-line stdout))
           (program (and tools (file-name-absolute-p tools)
                         (expand-file-name
                          (concat "bin/" (xdl-lsp-discovery-server-name)) tools))))
      (if (and program (xdl-lsp-discovery--program-p program))
          (list :program program)
        (list :no-tools t))))
   ((or (string-search xdl-lsp-discovery--unknown-option stderr)
        (string-search xdl-lsp-discovery--no-tools-directory stderr))
    (list :no-tools t))
   ((not (integerp code))
    (list :failure (format "%s" code)))
   (t
    (let ((line (xdl-lsp-discovery--last-line stderr)))
      (list :failure (if line (format "exit %d: %s" code line) (format "exit %d" code)))))))

(defun xdl-lsp-discovery-print-tools-path (dir callback)
  "Run the wrapper of DIR with `--print-tools-path', with no wait.
CALLBACK takes the exit code, the standard output and the standard
error.  The code is a string that names the error when the wrapper
does not start."
  ;; `finish' runs after the exit and the end of standard error, so that
  ;; the callback gets all of standard error.  It runs one second after the
  ;; exit at the latest, since a process that the wrapper starts can keep
  ;; the pipe open.
  ;;
  ;; Deliberate: the run has no time limit
  ;; (`docs/specs/server-discovery.md' §1.2).
  (let* ((default-directory (file-name-as-directory dir))
         (out (generate-new-buffer " *xdl-lsp-gradlew*"))
         (err-buffer (generate-new-buffer " *xdl-lsp-gradlew-stderr*"))
         (code nil)
         (exited nil)
         (closed nil)
         (finished nil)
         (finish
          (lambda ()
            (unless finished
              (setq finished t)
              (let ((stdout (with-current-buffer out (buffer-string)))
                    (stderr (with-current-buffer err-buffer (buffer-string))))
                (kill-buffer out)
                (kill-buffer err-buffer)
                (funcall callback code stdout stderr)))))
         (err (make-pipe-process
               :name "xdl-lsp-gradlew-stderr" :buffer err-buffer :noquery t
               :sentinel (lambda (_process _event)
                           (setq closed t)
                           (when exited (funcall finish)))))
         (command (if (xdl-lsp-discovery--windows-p)
                      (list "cmd.exe" "/d" "/c" (xdl-lsp-discovery-wrapper-name)
                            "--quiet" "--print-tools-path")
                    (list (expand-file-name (xdl-lsp-discovery-wrapper-name) dir)
                          "--quiet" "--print-tools-path"))))
    (condition-case oops
        (let ((process
               (make-process
                :name "xdl-lsp-gradlew" :buffer out :command command :noquery t
                :connection-type 'pipe :stderr err
                :sentinel (lambda (process _event)
                            (unless (process-live-p process)
                              (setq code (process-exit-status process)
                                    exited t)
                              (if closed
                                  (funcall finish)
                                (run-at-time 1 nil finish)))))))
          ;; The wrapper gets no standard input
          ;; (`docs/specs/server-discovery.md' §1.1).  `process-send-eof'
          ;; signals an error when the wrapper has already exited.
          (ignore-errors (process-send-eof process)))
      (file-error
       (delete-process err)
       (setq code (error-message-string oops))
       (run-at-time 0 nil finish)))))

(defun xdl-lsp-discovery--read-answers ()
  "The answers kept in `xdl-lsp-gradlew-answers-file'."
  (when (file-readable-p xdl-lsp-gradlew-answers-file)
    (with-temp-buffer
      (insert-file-contents xdl-lsp-gradlew-answers-file)
      (let ((answers (ignore-errors (read (current-buffer)))))
        (and (listp answers) answers)))))

(defun xdl-lsp-discovery--keep-answer (key answer)
  "Keep ANSWER, `allow' or `deny', for the wrapper KEY in the file."
  ;; Deliberate: the answers go to a file of the layer's own, and not
  ;; through `customize-save-variable', which writes the `custom-file' or
  ;; the init file of the user.
  (let ((answers (cons (cons key answer)
                       (assoc-delete-all key (xdl-lsp-discovery--read-answers)))))
    (make-directory (file-name-directory xdl-lsp-gradlew-answers-file) t)
    (with-temp-file xdl-lsp-gradlew-answers-file
      (let ((print-length nil)
            (print-level nil))
        (prin1 answers (current-buffer))
        (insert "\n")))))

(defun xdl-lsp-discovery--trusted-content-p (dir)
  "Non-nil when `trusted-content' covers the wrapper of DIR."
  ;; The test runs in a temporary buffer whose `buffer-file-truename' is
  ;; the wrapper's, since `trusted-content-p' reads only the current buffer.
  (and (fboundp 'trusted-content-p)
       (with-temp-buffer
         (setq buffer-file-truename
               (abbreviate-file-name
                (file-truename (expand-file-name (xdl-lsp-discovery-wrapper-name) dir))))
         (trusted-content-p))))

(defun xdl-lsp-discovery-allowed (dir &optional no-prompt)
  "Whether the wrapper of DIR may run: t, nil, or `unknown'.
The question of `xdl-lsp-gradlew' is asked when the answer is not
known, unless NO-PROMPT is non-nil, and then the result is `unknown'."
  (pcase xdl-lsp-gradlew
    ('always t)
    ('never nil)
    (_
     (let* ((key (directory-file-name (file-truename dir)))
            (session (gethash key xdl-lsp-discovery--session 'none))
            (kept (alist-get key (xdl-lsp-discovery--read-answers) nil nil #'equal)))
       (cond
        ((not (eq session 'none)) session)
        ((eq kept 'allow) t)
        ((eq kept 'deny) nil)
        ((xdl-lsp-discovery--trusted-content-p dir) t)
        (no-prompt 'unknown)
        (t
         (let ((answer (condition-case nil
                           (if (y-or-n-p (format "Run ./gradlew of %s to find its XDL tools? " dir))
                               'allow
                             'deny)
                         (quit nil))))
           (when answer
             (xdl-lsp-discovery--keep-answer key answer))
           (puthash key (eq answer 'allow) xdl-lsp-discovery--session)
           (eq answer 'allow))))))))

(defun xdl-lsp-discovery--cached (dir)
  "The answer of the wrapper of DIR in the cache, or nil."
  (let* ((key (xdl-lsp-discovery-cache-key dir))
         (answer (gethash key xdl-lsp-discovery--answers)))
    (if (or (plist-get answer :no-tools)
            (and (plist-get answer :program)
                 (xdl-lsp-discovery--program-p (plist-get answer :program))))
        answer
      (remhash key xdl-lsp-discovery--answers)
      nil)))

(defun xdl-lsp-discovery--ask-gradle (dir log callback)
  "Call CALLBACK with the answer of the wrapper of DIR, from the cache or a run.
LOG takes each line to show."
  (let ((key (xdl-lsp-discovery-cache-key dir))
        (cached (xdl-lsp-discovery--cached dir)))
    (cond
     (cached (funcall callback cached))
     ((gethash key xdl-lsp-discovery--runs)
      (push callback (gethash key xdl-lsp-discovery--runs)))
     (t
      (puthash key (list callback) xdl-lsp-discovery--runs)
      (funcall log (xdl-lsp-discovery--message-asking dir))
      (xdl-lsp-discovery-print-tools-path
       dir
       (lambda (code stdout stderr)
         (let ((answer (xdl-lsp-discovery-classify code stdout stderr))
               (waiting (gethash key xdl-lsp-discovery--runs)))
           (remhash key xdl-lsp-discovery--runs)
           (unless (plist-get answer :failure)
             (puthash key answer xdl-lsp-discovery--answers))
           (when-let ((program (plist-get answer :program)))
             (funcall log (format "Using the language server of the build's Gradle: %s" program)))
           (dolist (waiter (reverse waiting))
             (funcall waiter answer)))))))))

(defun xdl-lsp-discovery--override ()
  "The command of `xdl-lsp-program', or nil."
  (cond ((stringp xdl-lsp-program) (list xdl-lsp-program))
        ((consp xdl-lsp-program) xdl-lsp-program)))

(defun xdl-lsp-discovery--fallback ()
  "The result of `xdl-lsp' on variable `exec-path', or the error with the ways out."
  (if-let ((program (executable-find "xdl-lsp")))
      (list :command (list program) :source 'path)
    (list :error (xdl-lsp-discovery--message-none))))

(defun xdl-lsp-discovery-find (root callback &optional log)
  "Find the `xdl-lsp' program for ROOT, and call CALLBACK with the result.
The result is a plist, with `:command' and `:source', or `:error'.
CALLBACK runs before this function returns when no wrapper runs.  LOG
takes each line to show, `message' by default."
  (let ((log (or log (lambda (line) (message "xdl-lsp: %s" line))))
        (dir (and root (xdl-lsp-discovery-find-wrapper root))))
    (cond
     ((xdl-lsp-discovery--override)
      (funcall callback (list :command (xdl-lsp-discovery--override) :source 'override)))
     ((not (and dir (xdl-lsp-discovery-allowed dir)))
      (funcall callback (xdl-lsp-discovery--fallback)))
     (t
      (xdl-lsp-discovery--ask-gradle
       dir log
       (lambda (answer)
         (if-let ((program (plist-get answer :program)))
             (funcall callback (list :command (list program) :source 'gradle))
           (funcall log (if (plist-get answer :no-tools)
                            (xdl-lsp-discovery--message-no-tools dir)
                          (format "gradlew --print-tools-path failed in %s (%s)."
                                  dir (plist-get answer :failure))))
           (funcall callback (xdl-lsp-discovery--fallback)))))))))

(defun xdl-lsp-discovery-known (root)
  "The result for ROOT that needs no question and no run, or nil.
It is the result of `xdl-lsp-discovery-find' when the setting, the
answers and the cache decide it."
  (let ((dir (and root (xdl-lsp-discovery-find-wrapper root))))
    (cond
     ((xdl-lsp-discovery--override)
      (list :command (xdl-lsp-discovery--override) :source 'override))
     ((null dir) (xdl-lsp-discovery--fallback))
     (t
      (pcase (xdl-lsp-discovery-allowed dir t)
        ('unknown nil)
        ('nil (xdl-lsp-discovery--fallback))
        (_
         (let ((answer (xdl-lsp-discovery--cached dir)))
           (cond ((null answer) nil)
                 ((plist-get answer :program)
                  (list :command (list (plist-get answer :program)) :source 'gradle))
                 (t (xdl-lsp-discovery--fallback))))))))))

(provide 'xdl-lsp-discovery)
;;; xdl-lsp-discovery.el ends here
