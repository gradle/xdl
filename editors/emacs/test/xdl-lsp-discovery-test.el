;;; xdl-lsp-discovery-test.el --- Tests for the discovery of the server  -*- lexical-binding: t; -*-
;;
;;; Commentary:
;;
;; The tests of `editors/emacs/spacemacs-layer/xdl/xdl-lsp-discovery.el',
;; and of its wiring in `xdl-lsp-ensure' and `xdl-lsp-contact' of the
;; layer's `packages.el'.  A fake `gradlew' in a temporary directory
;; stands for the wrapper of a build.  From the repository root:
;;
;;   emacs -Q --batch -l editors/emacs/test/xdl-lsp-discovery-test.el \
;;         -f ert-run-tests-batch-and-exit
;;
;;; Code:

(require 'ert)
(require 'cl-lib)
(require 'eglot)

(load (expand-file-name "../spacemacs-layer/xdl/packages.el"
                        (file-name-directory (or load-file-name buffer-file-name)))
      nil t)

;; TODO: Test the Windows paths of `docs/specs/server-discovery.md' §1.1
;; and §4.  Today the fake wrappers are POSIX shell scripts.

(defvar xdl-test--tmp nil
  "The temporary directory of the running test.")

(defun xdl-test--write (file text &optional executable)
  "Write TEXT to FILE, executable when EXECUTABLE is non-nil, and return FILE."
  (make-directory (file-name-directory file) t)
  (with-temp-file file (insert text))
  (when executable (set-file-modes file #o755))
  file)

(defun xdl-test--path (name)
  "The file NAME under the temporary directory."
  (expand-file-name name xdl-test--tmp))

(defun xdl-test--server (tools)
  "A fake server under the tools directory TOOLS."
  (xdl-test--write (expand-file-name "bin/xdl-lsp" tools) "#!/bin/sh\nexit 0\n" t))

(defun xdl-test--build (dir script &optional url)
  "A build in DIR with the distribution URL, and a `gradlew' to run SCRIPT.
URL is `none' for a build with no wrapper properties."
  (unless (eq url 'none)
    (xdl-test--write (expand-file-name "gradle/wrapper/gradle-wrapper.properties" dir)
                     (format "distributionUrl=%s\n"
                             (or url "https\\://example.invalid/gradle-9.0-bin.zip"))))
  (xdl-test--write (expand-file-name "gradlew" dir)
                   (format "#!/bin/sh\necho run >> \"%s\"\n%s\n" (xdl-test--path "runs") script)
                   t)
  (directory-file-name dir))

(defun xdl-test--printing (tools)
  "A script that prints TOOLS, after it writes its directory."
  (format "pwd > \"%s\"\nprintf '%%s\\n' \"%s\"" (xdl-test--path "cwd") tools))

(defun xdl-test--runs ()
  "The number of times that the fake wrappers ran."
  (if (file-exists-p (xdl-test--path "runs"))
      (with-temp-buffer
        (insert-file-contents (xdl-test--path "runs"))
        (count-lines (point-min) (point-max)))
    0))

(defun xdl-test--path-server ()
  "A fake `xdl-lsp' on the variable `exec-path'."
  (let ((program (xdl-test--server (xdl-test--path "path tools"))))
    (push (file-name-directory program) exec-path)
    program))

(defun xdl-test--wait (predicate)
  "Wait at most 10 seconds for PREDICATE to return non-nil."
  (let ((deadline (+ (float-time) 10)))
    (while (and (not (funcall predicate)) (< (float-time) deadline))
      (accept-process-output nil 0.02))
    (should (funcall predicate))))

(defun xdl-test--find (root)
  "The result of `xdl-lsp-discovery-find' for ROOT, and the lines it logged."
  (let ((result nil)
        (lines nil))
    (xdl-lsp-discovery-find root (lambda (r) (setq result r)) (lambda (line) (push line lines)))
    (xdl-test--wait (lambda () result))
    (list result (reverse lines))))

(defmacro xdl-test--with-tmp (&rest body)
  "Run BODY with a temporary directory and no state of the discovery."
  (declare (indent 0))
  `(let* ((xdl-test--tmp (file-name-as-directory (make-temp-file "xdl discovery " t)))
          (exec-path (list "/usr/bin" "/bin"))
          (xdl-lsp-program nil)
          (xdl-lsp-gradlew 'always)
          (xdl-lsp-gradlew-answers-file (xdl-test--path "state/answers.eld"))
          (trusted-content nil))
     (xdl-lsp-discovery-reset)
     (clrhash xdl-lsp--waiting)
     (clrhash xdl-lsp--reported)
     (unwind-protect (progn ,@body)
       (delete-directory xdl-test--tmp t))))

(ert-deftest xdl-discovery-override-wins ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (build (progn (xdl-test--server tools)
                         (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools))))
           (xdl-lsp-program '("/opt/xdl/bin/xdl-lsp" "--log-file" "/tmp/x")))
      (should (equal (car (xdl-test--find build))
                     '(:command ("/opt/xdl/bin/xdl-lsp" "--log-file" "/tmp/x") :source override)))
      (should (= (xdl-test--runs) 0)))))

(ert-deftest xdl-discovery-runs-the-wrapper-above-the-root ()
  "The wrapper is above the root, and the tools path has a space."
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "gradle home with space/tools"))
           (program (xdl-test--server tools))
           (build (xdl-test--build (xdl-test--path "the build") (xdl-test--printing tools)))
           (root (expand-file-name "sub/project" build)))
      (make-directory root t)
      (pcase-let ((`(,result ,lines) (xdl-test--find root)))
        (should (equal result (list :command (list program) :source 'gradle)))
        (should (string-prefix-p "Asking the Gradle of" (car lines))))
      (should (equal (file-truename (string-trim (with-temp-buffer
                                                   (insert-file-contents (xdl-test--path "cwd"))
                                                   (buffer-string))))
                     (file-truename build))))))

(ert-deftest xdl-discovery-older-gradle-falls-back ()
  (xdl-test--with-tmp
    (let ((build (xdl-test--build
                  (xdl-test--path "build")
                  "echo \"Unknown command-line option '--print-tools-path'.\" >&2; exit 1"))
          (on-path (xdl-test--path-server)))
      (pcase-let ((`(,result ,lines) (xdl-test--find build)))
        (should (equal result (list :command (list on-path) :source 'path)))
        (should (= 1 (cl-count-if (lambda (line) (string-search "has no XDL tools" line)) lines)))))))

(ert-deftest xdl-discovery-no-tools-directory-falls-back ()
  (xdl-test--with-tmp
    (let ((build (xdl-test--build
                  (xdl-test--path "build")
                  "echo \"Cannot print the tools path: the Gradle installation in '/x' has no 'tools' directory.\" >&2; exit 1")))
      (xdl-test--path-server)
      (pcase-let ((`(,result ,lines) (xdl-test--find build)))
        (should (eq (plist-get result :source) 'path))
        (should (cl-some (lambda (line) (string-search "has no XDL tools" line)) lines))))))

(ert-deftest xdl-discovery-printed-directory-with-no-server-falls-back ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (build (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools))))
      (make-directory (expand-file-name "bin" tools) t)
      (xdl-test--path-server)
      (should (eq (plist-get (car (xdl-test--find build)) :source) 'path)))))

(ert-deftest xdl-discovery-other-failure-falls-back-and-is-not-cached ()
  (xdl-test--with-tmp
    (let ((build (xdl-test--build (xdl-test--path "build") "echo \"could not download\" >&2; exit 3")))
      (xdl-test--path-server)
      (pcase-let ((`(,result ,lines) (xdl-test--find build)))
        (should (eq (plist-get result :source) 'path))
        (should (cl-some (lambda (line) (string-search "exit 3: could not download" line)) lines)))
      (xdl-test--find build)
      (should (= (xdl-test--runs) 2)))))

(ert-deftest xdl-discovery-no-wrapper-falls-back ()
  (xdl-test--with-tmp
    (let ((root (xdl-test--path "no build"))
          (on-path (xdl-test--path-server)))
      (make-directory root t)
      (should (equal (car (xdl-test--find root)) (list :command (list on-path) :source 'path))))))

(ert-deftest xdl-discovery-error-names-the-three-ways-out ()
  (xdl-test--with-tmp
    (let ((root (xdl-test--path "no build")))
      (make-directory root t)
      (let ((error (plist-get (car (xdl-test--find root)) :error)))
        (should (string-search "Gradle with XDL support" error))
        (should (string-search "xdl-lsp on PATH" error))
        (should (string-search "xdl-lsp-program" error))))))

(ert-deftest xdl-discovery-one-run-per-distribution ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (program (xdl-test--server tools))
           (first (xdl-test--build (xdl-test--path "first") (xdl-test--printing tools)))
           (second (xdl-test--build (xdl-test--path "second") (xdl-test--printing tools))))
      (should (equal (plist-get (car (xdl-test--find first)) :command) (list program)))
      (should (equal (plist-get (car (xdl-test--find second)) :command) (list program)))
      (should (= (xdl-test--runs) 1)))))

(ert-deftest xdl-discovery-two-finds-at-once-share-one-run ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (build (progn (xdl-test--server tools)
                         (xdl-test--build (xdl-test--path "build")
                                          (concat "sleep 0.3\n" (xdl-test--printing tools)))))
           (results nil))
      (dotimes (_ 2)
        (xdl-lsp-discovery-find build (lambda (result) (push result results)) #'ignore))
      (xdl-test--wait (lambda () (= (length results) 2)))
      (should (equal (mapcar (lambda (result) (plist-get result :source)) results) '(gradle gradle)))
      (should (= (xdl-test--runs) 1)))))

(ert-deftest xdl-discovery-vanished-program-is-looked-up-again ()
  (xdl-test--with-tmp
    (let* ((old-tools (xdl-test--path "old/tools"))
           (new-tools (xdl-test--path "new/tools"))
           (old-program (xdl-test--server old-tools))
           (new-program (xdl-test--server new-tools))
           (answer (xdl-test--write (xdl-test--path "answer") old-tools))
           (build (xdl-test--build (xdl-test--path "build") (format "cat \"%s\"; echo" answer))))
      (should (equal (plist-get (car (xdl-test--find build)) :command) (list old-program)))
      (delete-file old-program)
      (xdl-test--write answer new-tools)
      (should (equal (plist-get (car (xdl-test--find build)) :command) (list new-program)))
      (should (= (xdl-test--runs) 2)))))

(ert-deftest xdl-discovery-cache-keys ()
  (xdl-test--with-tmp
    (let ((none (xdl-test--build (xdl-test--path "none") "" 'none))
          (absolute (xdl-test--build (xdl-test--path "absolute") ""
                                     "https\\://services.gradle.org/distributions/gradle-9.0-bin.zip"))
          (relative (xdl-test--build (xdl-test--path "relative") "" "../dist/gradle.zip")))
      (should (equal (xdl-lsp-discovery-cache-key none) (concat "wrapper:" none)))
      (should (equal (xdl-lsp-discovery-cache-key absolute)
                     "https://services.gradle.org/distributions/gradle-9.0-bin.zip"))
      (should (equal (xdl-lsp-discovery-cache-key relative) (concat relative "|../dist/gradle.zip"))))))

(ert-deftest xdl-discovery-never-runs-no-wrapper ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (build (progn (xdl-test--server tools)
                         (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools))))
           (xdl-lsp-gradlew 'never))
      (xdl-test--path-server)
      (should (eq (plist-get (car (xdl-test--find build)) :source) 'path))
      (should (= (xdl-test--runs) 0)))))

(ert-deftest xdl-discovery-asks-once-and-keeps-the-answer ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (program (xdl-test--server tools))
           (build (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools)))
           (xdl-lsp-gradlew 'ask)
           (prompts nil))
      (cl-letf (((symbol-function 'y-or-n-p) (lambda (prompt) (push prompt prompts) t)))
        (should (equal (plist-get (car (xdl-test--find build)) :command) (list program)))
        (xdl-lsp-discovery-reset)
        (should (equal (plist-get (car (xdl-test--find build)) :command) (list program))))
      (should (equal prompts (list (format "Run ./gradlew of %s to find its XDL tools? " build))))
      (should (equal (with-temp-buffer
                       (insert-file-contents xdl-lsp-gradlew-answers-file)
                       (read (current-buffer)))
                     (list (cons (directory-file-name (file-truename build)) 'allow)))))))

(ert-deftest xdl-discovery-a-no-runs-nothing-and-is-not-asked-again ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (build (progn (xdl-test--server tools)
                         (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools))))
           (xdl-lsp-gradlew 'ask)
           (prompts 0))
      (xdl-test--path-server)
      (cl-letf (((symbol-function 'y-or-n-p) (lambda (_) (cl-incf prompts) nil)))
        (should (eq (plist-get (car (xdl-test--find build)) :source) 'path))
        (xdl-lsp-discovery-reset)
        (should (eq (plist-get (car (xdl-test--find build)) :source) 'path)))
      (should (= prompts 1))
      (should (= (xdl-test--runs) 0)))))

(ert-deftest xdl-discovery-a-quit-falls-back-for-the-session ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (build (progn (xdl-test--server tools)
                         (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools))))
           (xdl-lsp-gradlew 'ask)
           (prompts 0))
      (xdl-test--path-server)
      (cl-letf (((symbol-function 'y-or-n-p) (lambda (_) (cl-incf prompts) (signal 'quit nil))))
        (xdl-test--find build)
        (xdl-test--find build)
        (xdl-lsp-discovery-reset)
        (xdl-test--find build))
      (should (= prompts 2))
      (should (= (xdl-test--runs) 0)))))

(ert-deftest xdl-discovery-trusted-content-needs-no-question ()
  (skip-unless (fboundp 'trusted-content-p))
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (program (xdl-test--server tools))
           (build (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools)))
           (xdl-lsp-gradlew 'ask)
           (trusted-content (list (file-name-as-directory (abbreviate-file-name (file-truename build))))))
      (cl-letf (((symbol-function 'y-or-n-p) (lambda (_) (error "Asked"))))
        (should (equal (plist-get (car (xdl-test--find build)) :command) (list program)))))))

(ert-deftest xdl-discovery-known-needs-a-run-first ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (program (xdl-test--server tools))
           (build (xdl-test--build (xdl-test--path "build") (xdl-test--printing tools)))
           (xdl-lsp-gradlew 'ask))
      (cl-letf (((symbol-function 'y-or-n-p) (lambda (_) t)))
        (should (null (xdl-lsp-discovery-known build)))
        (xdl-test--find build))
      (should (equal (xdl-lsp-discovery-known build) (list :command (list program) :source 'gradle)))
      (should (= (xdl-test--runs) 1)))))

(defmacro xdl-test--with-eglot-stubs (connections &rest body)
  "Run BODY with eglot's connection stubbed, recording into CONNECTIONS.
Each element of CONNECTIONS is `(connect CONTACT)' or `(ensure BUFFER)'."
  (declare (indent 1))
  `(cl-letf (((symbol-function 'eglot-current-server) #'ignore)
             ((symbol-function 'eglot--guess-contact)
              (lambda (&rest _)
                (list '(xdl-ts-mode) (cons 'transient default-directory) 'xdl-lsp-server
                      (xdl-lsp-contact nil (cons 'transient default-directory)) '("xdl"))))
             ((symbol-function 'eglot--connect)
              (lambda (&rest args) (push (list 'connect (nth 3 args)) ,connections)))
             ((symbol-function 'eglot-ensure)
              (lambda () (push (list 'ensure (current-buffer)) ,connections))))
     ,@body))

(defun xdl-test--buffer (file)
  "A buffer visiting FILE, which is not read."
  (let ((buffer (generate-new-buffer (file-name-nondirectory file))))
    (with-current-buffer buffer
      (setq buffer-file-name file
            default-directory (file-name-directory file)))
    buffer))

(ert-deftest xdl-ensure-connects-one-server-when-the-wrapper-answers ()
  (xdl-test--with-tmp
    (let* ((tools (xdl-test--path "dist/tools"))
           (program (xdl-test--server tools))
           (build (xdl-test--build (xdl-test--path "build")
                                   (concat "sleep 0.2\n" (xdl-test--printing tools))))
           (first (xdl-test--buffer (expand-file-name "build.gradle.xdl" build)))
           (second (xdl-test--buffer (expand-file-name "settings.gradle.xdl" build)))
           (connections nil))
      (unwind-protect
          (xdl-test--with-eglot-stubs connections
            (with-current-buffer first (xdl-lsp-ensure))
            (with-current-buffer second (xdl-lsp-ensure))
            (xdl-test--wait (lambda () connections))
            (accept-process-output nil 0.3)
            (should (equal connections (list (list 'connect (list 'xdl-lsp-server program)))))
            (should (= (xdl-test--runs) 1)))
        (kill-buffer first)
        (kill-buffer second)))))

(ert-deftest xdl-ensure-defers-a-known-result-to-eglot-ensure ()
  (xdl-test--with-tmp
    (let* ((xdl-lsp-program "/opt/xdl/bin/xdl-lsp")
           (buffer (xdl-test--buffer (xdl-test--path "build/build.gradle.xdl")))
           (connections nil))
      (unwind-protect
          (xdl-test--with-eglot-stubs connections
            (with-current-buffer buffer
              (xdl-lsp-ensure)
              (should (equal connections (list (list 'ensure buffer))))
              (should (equal (xdl-lsp-contact nil (cons 'transient default-directory))
                             '(xdl-lsp-server "/opt/xdl/bin/xdl-lsp")))))
        (kill-buffer buffer)))))

(ert-deftest xdl-ensure-shows-the-error-once-per-root ()
  (xdl-test--with-tmp
    (let* ((root (xdl-test--path "no build/"))
           (first (xdl-test--buffer (expand-file-name "a.xdl" root)))
           (second (xdl-test--buffer (expand-file-name "b.xdl" root)))
           (connections nil)
           (messages nil))
      (make-directory root t)
      (unwind-protect
          (xdl-test--with-eglot-stubs connections
            (cl-letf (((symbol-function 'message)
                       (lambda (format &rest args) (push (apply #'format-message format args) messages))))
              (with-current-buffer first (xdl-lsp-ensure))
              (with-current-buffer second (xdl-lsp-ensure)))
            (should (null connections))
            (should (equal messages (list (concat "xdl-lsp: " (xdl-lsp-discovery--message-none))))))
        (kill-buffer first)
        (kill-buffer second)))))

(provide 'xdl-lsp-discovery-test)
;;; xdl-lsp-discovery-test.el ends here
