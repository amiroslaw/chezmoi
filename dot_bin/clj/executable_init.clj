#!/usr/bin/env bb
;; TODO
; counter in rofi-menu!
; in rofi-menu keybindings descriptions does't show in msg

(require '[babashka.process :as ps :refer [$ shell process sh]]
         '[clojure.string :as str]
         '[babashka.fs :as fs]
         '[taoensso.timbre :as timbre]
         '[taoensso.timbre.appenders.core :as appenders]
         '[clojure.core.match :refer [match]]
         '[clojure.java.io :as io]
         '[cheshire.core :as json])
;; TODO print error if provided wrong arguments for matching and format
(def ^:private default-options {:prompt "Select", :width "500px", :height 23, :format "s", :matching "normal", :multi "", :msg "", :keys "", :auto-select "", :no-custom "", :only-match ""})
(def ^:private matching-algorithm #{"normal" "regex" "glob" "fuzzy" "prefix"})
(def ^:private default-color "#08D9D6")

(timbre/merge-config!
  {:appenders {:spit (appenders/spit-appender {:fname "/tmp/clj/scripts.log"})}})
; it can take a vector as msg wth java exception
(defn log!
  "Logs a message at a specified log level using Timbre. Logs will be saved in /tmp/clj/scripts.log.
    Parameters:
    - msg: The message to be logged.
    - level: The log level, which can be :info, :error, or :warn. Defaults to :info if not provided."
  ([msg]
   {:pre [(some? msg)]}
   (log! msg :info))
  ([msg level]
   {:pre [(some? msg) (contains? #{:info :error :warn} level)]}
   (case level
     :info (timbre/info msg)
     :error (timbre/error msg)
     :warn (timbre/warn msg)
     (timbre/info msg))))

(defn- create-keys-bindings [opts]
  {:pre [(sequential? opts)] :post [(sequential? %)]}
  (map-indexed (fn [index [keybinding title]]
                 [(format " -kb-custom-%d '%s' " (inc index) keybinding)
                  (format "<span color='%s'>'%s'</span>:%s " default-color keybinding title)])
               opts))

(defn- add-keys [defaults keys-opt]
  {:pre [(map? defaults) (sequential? keys-opt)] :post [(map? %)]}
  (let [keys (create-keys-bindings keys-opt)
        keybindings (map first keys)
        titles (map second keys)]
    (assoc defaults :keys (str/join " " keybindings)
                    :msg (str (:msg defaults) (str/join " " titles)))))

(defn- verify-matching-arg [options]
  {:pre [(map? options)] :post [(map? %)]}
  (let [m (:matching options)]
      (if (contains? matching-algorithm m)
        (assoc options :matching m)
        (do (println m "-> Invalid option for flag -matching, use " (str/join ", " matching-algorithm)) (assoc options :matching (:matching default-options))))))
;; with eg. :auto-select false it will match
(defn- combine-options [opts]
  {:pre [(map? opts)] :post [(map? %)]}
  (cond-> (merge default-options opts)
          (:multi opts) (assoc :multi " -multi-select")
          (:auto-select opts) (assoc :auto-select " -auto-select")
          (:no-custom opts) (assoc :no-custom " -no-custom")
          (:only-match opts) (assoc :only-match " -only-match")
          (seq (:filter opts)) (assoc :filter (format " -filter '%s'" (:filter opts)))
          (contains? opts :matching) verify-matching-arg
          (seq (:msg opts)) (assoc :msg (str (:msg opts) " ")) ;; or change to %n new line
          (seq (:keys opts)) (add-keys (:keys opts))))

(defn notify-error!
  "Notifies the user of an error message and logs it. Optionally exits the program.
  Parameters:
  - msg: The error message to be displayed and logged.
  - exit: A boolean indicating whether to exit the program after notifying and logging the error. Defaults to false."
  ([msg]
   {:pre [(some? msg)]}
   (notify-error! msg false))
  ([msg exit?]
   {:pre [(some? msg) (boolean? exit?)]}
   (sh "notify-send -u critical" "Error:" msg)
   (log! msg :error)
   (when exit? (System/exit 1))))

(defn- lines->vec
  "Splits a string into a vector of lines. Blank strings return an empty vector."
  [string]
  {:pre [(or (nil? string) (string? string))] :post [(vector? %)]}
  (if (str/blank? string)
    []
    (vec (str/split-lines string))))

(defn exec!
  "Executes a shell command and handles errors.
  Call as:
    (exec! cmd arg1 arg2 ... opts?)
    (exec! opts? cmd arg1 arg2 ...)
    (exec! [cmd arg1 arg2] opts?)

  Options map (optional):
  - :exit?       Exit the program on error. Default true. (Blocking mode only.)
  - :notify?     Display desktop notification on error via notify-send. Default true.
  - :background? Launch and return immediately, no wait for completion. Default false.
  - :log?        Log command to /tmp/clj/scripts.log. Default false.
  - :lines?      Return output as a vector of lines (omits blank output as []). Default false.
  - :out-map?    Return the complete execution map {:out ... :err ... :exit ...} instead of just :out. Default false.
  - :in          Input for the process (string, stream, etc.).
  - :dir         Working directory for the process.
  - :env         Extra environment variables map.

  Returns:
  - Blocking success: output string (or vector of lines if :lines? true, or map if :out-map? true).
  - Blocking error: exits program if :exit? true; returns nil (or full map if :out-map? true) if :exit? false. You can do in a script (when (exec! 'ls') ..)
  - Background mode: returns the running Process object."
  ;; TODO  input block script

  ; (exec! "wl-copy" {:in "test" :exit? false})
  [& args]
  {:pre [(seq args)]}
  (let [opts?      (map? (first args))
        opts-last? (and (not opts?) (map? (last args)))
        opts       (cond opts? (first args) opts-last? (last args) :else {})
        raw-cmd    (cond opts? (rest args) opts-last? (butlast args) :else args)
        tokens     (vec (remove nil? (flatten raw-cmd)))
        {:keys [exit? notify? background? log? lines? out-map? all? in dir env out err]
         :or   {exit? true notify? true background? false log? false lines? false out-map? false all? false}} opts
        output-map? (or out-map? all?)]
    (when (empty? tokens)
      (throw (IllegalArgumentException. "exec!: command cannot be empty")))
    (when log?
      (log! (format "%s\noptions: %s" (str/join " " tokens) opts)))
    (try
      (let [proc-opts (cond-> (cond
                                in          {:out (or out :discard) :err (or err :discard)}
                                background? {:out (or out :inherit) :err (or err :inherit)}
                                :else       {:out (or out :string)  :err (or err :string)})
                        in  (assoc :in in)
                        dir (assoc :dir dir)
                        env (assoc :extra-env env))]
        (if background?
          (process tokens proc-opts)
          (let [{p-out :out p-err :err p-exit :exit :as res} @(process tokens proc-opts)]
            (if (zero? p-exit)
              (cond
                output-map? res
                lines?      (lines->vec p-out)
                :else       p-out)
              (let [cmd-str (str/join " " tokens)
                    err-msg (cond
                              (not (str/blank? p-err)) p-err
                              (not (str/blank? p-out)) p-out
                              :else (format "Command failed with exit code %s: %s" p-exit cmd-str))]
                (if notify?
                  (notify-error! err-msg exit?)
                  (do
                    (log! err-msg :error)
                    (when exit? (System/exit 1))))
                (when output-map? res))))))
      (catch Exception e
        (let [cmd-str (str/join " " tokens)
              err-msg (format "Failed to execute '%s': %s" cmd-str (.getMessage e))]
          (if notify?
            (notify-error! err-msg exit?)
            (do
              (log! err-msg :error)
              (when exit? (System/exit 1))))
          nil)))))

(defn- replace [text pattern color]
  {:pre [(string? text) (some? pattern) (string? color)] :post [(string? %)]}
  (str/replace text (re-pattern (str pattern)) (format "<span color='%s'>%s</span>" color pattern)))

(defn- apply-style [text styles]
  {:pre [(or (nil? text) (string? text)) (or (nil? styles) (sequential? styles))]
   :post [(string? %)]}
  (let [txt (atom (or text ""))]
    (doseq [style styles]
      (if (map? style)
        (doseq [[k v] style] (swap! txt replace k v))
        (swap! txt replace style default-color)))
    @txt))

;(defn escape-rofi-label [label]
;  (string/escape label {\& "&amp;"}))
(defn notify!
  "Send a notification using the 'notify-send' command.
    (notify! \"msg\" \"body red and default styles \" [\"default\" {\" red \" \"pink\"}])
    Parameters:
    - msg: The message to display in the notification.
    - body: Optional. The body text of the notification.
    - style: Optional. The style to apply to the notification body. Vector with text patterns or map with {pattern: colour}."
  ([msg]
   {:pre [(string? msg)]}
   (notify! msg nil nil))
  ([msg body]
   {:pre [(string? msg) (or (nil? body) (string? body))]}
   (notify! msg body nil))
  ([msg body style]
   {:pre [(string? msg) (or (nil? body) (string? body)) (or (nil? style) (sequential? style))]}
   (sh "notify-send" msg (apply-style body style))))

(defn dialog!
  "Displays a dialog using 'rofi' with the given message and optional style.
  Parameters:
    msg   - The message to display in the dialog.
    style - Optional. The style to apply to the message. Vector with text patterns or map with {pattern: colour}."
  ([msg]
   {:pre [(string? msg)]}
   (dialog! msg nil))
  ([msg style]
   {:pre [(string? msg) (or (nil? style) (sequential? style))]}
   (sh "rofi -markup -e" (apply-style msg style))))

(defn rofi-input!
  "Displays an input dialog using the `rofi` command-line tool with optional configuration.
  Parameters:
  - `options`: An optional map of configuration options for the input dialog. Supported keys include:
    - `:prompt` - A string to display as the prompt in the input dialog.
    - `:width` - A string specifying the width of the input dialog window. It accepts units like '80px', '80%', or '80ch'.
    - `:msg` - A string to display as a message in the input dialog. It supports Pango markup (like html) for styling.
  Returns:
  A string representing the user's input, with any trailing newline characters removed. If the input dialog is escaped, it returns empty string.
  Usage:
  (rofi-input!)
  (rofi-input! {:prompt \"Enter your name\" :msg \"<b>Note:</b> This is a required field.\"})"
  ([] (rofi-input! {}))
  ([options]
   {:pre [(map? options)] :post [(string? %)]}
   (as-> (combine-options options) opt                      ;; as is not needed
         (format "rofi -monitor -4 -theme-str 'window {width: %s;}' -l 0 -dmenu -p '%s' %s" (:width opt) (:prompt opt) (:msg opt))
         (sh opt)
         (:out opt)
         (str/replace opt #"\n" ""))))

(defn- rofi-dynamic-width [prompt]
  {:pre [(string? prompt)] :post [(string? %)]}
  (rofi-input! {:prompt prompt, :width (str (+ 11 (count prompt)) "ch")}))

(defn rofi-number-input!
  "Displays a number input dialog using the `rofi` command-line tool with an optional `prompt`.
  Parameters:
  - `prompt`: An optional string to display as the prompt in the input dialog. Defaults to \"Enter number\" if not provided.

  Returns:
  - A parsed long integer if the user enters a valid number.
  - `nil` if the input dialog is escaped or if the input is empty.
  - If the input is not a valid number, the function recursively re-displays the input dialog.

  Usage:
  ```clojure
  (rofi-number-input!)
  (rofi-number-input! \"Enter your age\")
  ```"
  ([] (rofi-number-input! "Enter number"))
  ([prompt]
   {:pre [(string? prompt)]}
   (rofi-number-input! prompt (rofi-dynamic-width prompt)))
  ([prompt out]
   {:pre [(string? prompt) (or (nil? out) (string? out))]
    :post [(or (nil? %) (number? %))]}
   (let [out-parsed (parse-long out)]
     (cond
       (empty? out) nil                                     ; exit rofi
       (number? out-parsed) out-parsed
       :else (rofi-number-input! prompt (rofi-dynamic-width prompt))))))

(defn rofi-indexes->inputs 
  "Helper for rofi-menu that returns indexes → format -i. Converts selected menu items"
  [selected-menu-items inputs]
    {:pre [(sequential? selected-menu-items) (sequential? inputs)] :post [(seq? %)]}
  (->> selected-menu-items
       (map parse-long)
       (map #(nth inputs %))))

(defn- rofi-menu-return [selected exit]
  {:pre [(or (nil? selected) (string? selected)) (or (nil? exit) (number? exit))]
   :post [(map? %)]}
  (cond
    (= 0 exit) {:out (lines->vec selected), :exit true}
    (= 1 exit) {:out [], :exit nil}                         ; escape rofi
    (and (>= exit 10) (< exit 30)) {:out (lines->vec selected), :key (- exit 10), :exit true} ; keybinding
    :else (do (notify-error! "Rofi error")                  ; error
              {:out [], :err "Rofi error", :exit false})))

(defn- rofi-command [opt height msg]
  {:pre [(map? opt) (number? height) (string? msg)] :post [(string? %)]}
  (format "rofi -case-smart -monitor -4 -format %s -l %s -matching %s -dmenu -p '%s' -theme-str 'window {width: %s;}' %s %s %s %s %s %s %s"
          (:format opt) height (:matching opt) (:prompt opt) (:width opt) (:multi opt) (:auto-select opt) (:no-custom opt) (:only-match opt) (:filter opt) (:keys opt) (or msg "")))

(defn rofi-menu!
  "Displays a menu using the `rofi` command-line tool with the given `entries` and optional `options`.

  Parameters:
  - `entries`: A collection of strings or a single string (entries separated with new lines) representing the menu items to be displayed.
  - `options`: An optional map of configuration options for the menu. Supported keys include:
    - `:prompt` - A string to display as the prompt in the menu.
    - `:width` - A string specifying the width of the menu window. It accepts following units: 80px;80%;80ch
    - `:height` - An integer specifying the maximum number of visible entries in the menu. Default: 24
    - `:multi` - A boolean indicating whether multiple selections are allowed, default: false
    - `:auto-select` - A boolean indicating whether auto select is enabled. Selects the last entry on the list, default: false
    - `:no-custom` - A boolean indicating whether no custom is enabled. Don't accept custom entry, default: false
    - `:only-match` - Force selection to be given entry, disallow no match/esc, default: false
    - `:filter` - A string for Pre-set filter
    - `:matching` - Set the matching algorithm. (normal, regex, glob, fuzzy, prefix), default: normal
    - `:msg` - A string of strings to display as a message in the menu.
    - `:keys` - A vector of keybindings for custom actions. It accepts pango markup(html like). Msg should fit in one line otherwise it will show fewer entries, use width to adjust.
    - `:format` - A character specifying the format of the output. Default: 's' - string. 'i'/'d' - index of the selected item 0/1 based index.

  Returns:
  A map with the following keys:
  - `:out` - A vector of selected entries if the user made a selection, an empty vector if the menu was escaped or error appeared.
  - `:key` - An integer representing the custom keybinding was used, or nil otherwise.
  - `:exit` - Represents the output state: true if an item was selected; nil for escape and false for error.
  - `:err` - A string with an error message if an error occurred, or nil otherwise.

  Usage:
  ```clojure
  (def keys [[\"Alt-j\" \"anonymous function\" (fn [] (println \"fun in keys\"))] [\"Alt-q\" \"stop function\" :stop]])
  (def user-options {:prompt \"Prompt name \", :format \\i :width \"500px\", :multi true, :msg \"message body with <b>html</b>\", :keys keys})
  (rofi-menu! [\"a\" \"b\" \"c\"] user-options)
  ```"
  ([entries]
   {:pre [(or (string? entries) (sequential? entries))]}
   (rofi-menu! entries {}))
  ;; TODO 
  ;; maybe returning :out-str → converted list to string, it would be good for non multiple menu selection 
  ; add prompt param
  ; ([entries prompt] (rofi-menu! entries {:prompt (format "%s: (%d)" prompt (count entries))}))
  ; ([entries prompt options] {:pre [(map? options)
  ([entries options]
   {:pre [(or (string? entries) (sequential? entries))
          (map? options)
          (if (contains? options :keys) (vector? (:keys options)) true)]
    :post [(map? %)]}
   (let [opt (combine-options options)
         height (min (count entries) (:height opt))
         entries (if (string? entries) entries (str/join "\n" entries)) ; todo ? (vec entries)
         msg     (some->> (not-empty (:msg opt)) (format " -markup -mesg \"%s\""))
         ; cmd (rofi-command opt height msg)
        {:keys [exit out]} (sh {:in entries} (rofi-command opt height msg))]
                               ; (println cmd)
    (rofi-menu-return out exit))))

(defn create-dir!
  "Creates a directory at the specified path. If the path is invalid, an error notification is triggered.
  A path can have nested directories as mkdir -p."
  [path]
  {:pre [(some? path)] :post [(or (nil? %) (string? %))]}
  (try
    (str (fs/create-dirs path))
    (catch Exception e
      (notify-error! (str "Invalid path for a new dir: " path)))))

(def default-scratchpad-dir "/tmp/clj/")
(def default-scratchpad-suffix ".adoc")
(def default-scratchpad-name "scratchpad")
;; TODO add TERM_FONT
(defn scratchpad!
  "Creates or opens a scratchpad text file in a terminal editor.

    If the provided text is a file, it opens the file in the terminal editor.
    Otherwise, it creates a temporary file with the given text and opens it.

    Parameters:
    - txt: The text content or file path to be opened in the editor.
    - opts: An optional map of options:
      - :terminal: Specifies the terminal type (:light or :wez). Wezterm has non-standard cli options.
      - :dir: Directory where the scratchpad file will be created.
      - :name: Name of the scratchpad file.
      - :prefix: Prefix for the scratchpad file name.
      - :suffix: Suffix for the scratchpad file name, it can be an extension file.

    Uses environment variables to determine terminal commands."
  ([txt]
   {:pre [(string? txt)]}
   (scratchpad! txt {:terminal :light, :dir default-scratchpad-dir :suffix default-scratchpad-suffix}))
  ([txt opts]
   {:pre [(string? txt) (map? opts)]}
   (let [term-cmd (if (= (:terminal opts) :wez)
                    (str (System/getenv "TERMINAL") (System/getenv "TERM_RUN"))
                    (str (System/getenv "TERM_LT") (System/getenv "TERM_LT_RUN")))
         dir (if-let [dir (:dir opts)]
               dir
               default-scratchpad-dir)
         name (if-let [name (:name opts)]
                name
                default-scratchpad-name)
         prefix (if-let [prefix (:prefix opts)]
                  (str prefix "-")
                  "")
         suffix (if-let [suffix (:suffix opts)]
                  suffix
                  default-scratchpad-suffix)]
     (if (fs/regular-file? txt)
       (sh (format term-cmd name (str "nvim " txt)))
       (do (create-dir! dir)
           (let [file (.toString (fs/create-temp-file {:dir dir :prefix prefix :suffix suffix}))]
             (spit file txt)
             (sh (format term-cmd name "nvim") file)))))
   ))

(defn editor!
  "Opens the given input in a GUI editor. It needs 'GUI_EDITOR' environment variable.
  If the input is a regular file, it opens it directly."
  ([input]
   {:pre [(string? input)]}
   (if-let [editor-name (System/getenv "GUI_EDITOR")]
     (editor! input editor-name)
     (notify-error! "No GUI editor found")))
  ([input editor-name]
   {:pre [(string? input) (string? editor-name)]}
   (if (fs/regular-file? input)
     (sh editor-name input)
     (let [file (.toString (fs/create-temp-file {:dir    (create-dir! default-scratchpad-dir)
                                                 :prefix "clj-" :suffix default-scratchpad-suffix}))]
       (spit file input)
       (sh editor-name file)))))

(defn get-properties!
  "Loads properties from a file at the given path if it is a regular file. It needs to be a java properties file.
  Returns a map with the property names and values. List has to be split by ','"
  ([path]
   {:pre [(some? path)]}
   (if (fs/regular-file? path)
     (with-open [is (io/input-stream (fs/file path))]
       (doto (new java.util.Properties)
         (.load is)
         (.stringPropertyNames)))                           ;; TODO maybe convert keys to keywords
     (notify-error! (str "No config file " path))))
  ([path key]
   {:pre [(some? path) (some? key)]}
   (get (get-properties! path) key)))

(defn format-cmds!
  "Format cmds for subcommands from babashka.cli. It is useful for generating a help option."
  [table]
  {:pre [(sequential? table)] :post [(string? %)]}
  (format "Commands:%n%s%n"
          (transduce (comp (filter (comp seq :cmds))
                           (map (fn format-row
                                  [{:keys [cmds desc]}]
                                  (format "  %s: %s %n"
                                          (str/join " " cmds)
                                          (if (empty? desc) ""
                                                            desc)))))
                     (fn join-lines
                       ([] "")
                       ([a] a)
                       ([a b] (str a b)))
                     table)))

(def UTF-8 (java.nio.charset.StandardCharsets/UTF_8))
(def url-pattern "https?://[^/]+") ; should't it be [^\\s]
(defn url? [url-str]
  {:post [(boolean? %)]}
  (and (string? url-str)
       (try (io/as-url url-str)
            true
            (catch Exception _
              false))))

(defn url-params
  "Parses URL parameters.
  There are two arities:
  1. ([url param]) - Returns the value of the specified parameter from the URL or nil.
  2. ([url]) - Returns a map of all parameters and their values from the URL or nil if no parameters."
  ([url param]
   {:pre  [(url? url) (string? param)]
    :post [(or (nil? %) (string? %))]}
   (get (url-params url) param))
  ([url]
   {:pre  [(url? url)]
    :post [(or (nil? %) (map? %))]}
   (if-let [params (second (str/split url #"\?"))]
     (-> params
         (java.net.URLDecoder/decode UTF-8)
         (str/split #"&")
         (->> (into {} (map #(str/split % #"="))))))))

(defn http-error-handler!
  ([response]
   {:pre [(map? response)]}
   (http-error-handler! response nil))
  ([response json-error-path]
   {:pre [(map? response) (or (nil? json-error-path) (sequential? json-error-path))]}
   (let [status (:status response)
         body (json/parse-string (:body response) true)]
     (if (= status 200)
       body
       (notify-error! (format "HTTP error: %s\n%s" status (get-in body json-error-path body)) true)
       ))))

(defn- trim-col
  "Trim a column to a specified length, padding with spaces if necessary
 Parameters:
 - column: The string to trim
 - length: The desired length of the output string (default is 20)
 Returns:
 - A string of the specified length"
  ([column]
   {:pre [(string? column)] :post [(string? %)]}
   (trim-col column 20))
  ([column length]
   {:pre [(string? column) (number? length)] :post [(string? %)]}
   (let [current-length (count column)]
     (if (>= current-length length)
       (str (subs column 0 length))
       (str column (apply str (repeat (- length current-length) " ")))))))

(defn- transform-subcmd
  "Transforms a subcommand map from cli lib into a standardized format."
  [subcmd]
  {:pre [(map? subcmd)] :post [(map? %)]}
  (let [{:keys [cmds spec desc]} subcmd
        opts (if spec
               (mapv (fn [[k v]]
                       {:name (name k)
                        :opt-desc (:desc v)
                        :coerce (:coerce v)})
                     spec)
               [])]
    {:cmd (first cmds), :desc (or desc ""), :opts opts}))

(defn- format-opt
  "Formats a single option for Zsh completion."
  [{:keys [name opt-desc coerce]}]
  {:pre [(string? name) (string? opt-desc)] :post [(string? %)]}
  (let [action (match [coerce]
                      [:int] ":Int:"
                      [:long] ":Long:"
                      [:double] ":Double:"
                      [(_ :guard #(number? %))] ":Number:" ;; maybe not needed previous
                      [:boolean] ""
                      [:paths] ":Filename:_files"
                      [(_ :guard #(vector? %))] ":Filename:_files"
                      :else ":String:")]
    (format "'--%s[%s]%s'" name opt-desc action)))

(defn- format-subcmd
  "Builds list of commands and arguments for Zsh completion."
  [{:keys [cmd desc opts] :as subcmd}]
  {:pre [(map? subcmd)] :post [(map? %)]}
  (let [command (format "'%s:%s'" (or cmd " ") desc)
        opt (str/join " " (map format-opt opts))
        arg (format "%s) _arguments %s ;;" (or cmd "*") opt)]
    {:cmd command :arg arg}))

(defn- format-completion
  "Formats a Zsh completion script for a list of subcommands."
  [subcmds]
  {:pre [(sequential? subcmds)] :post [(string? %)]}
  (let [file-name-with-ext (fs/file-name *file*)
        file-name (first (fs/split-ext file-name-with-ext))
        completion (map format-subcmd subcmds)
        cmds (str/join " " (mapv :cmd completion))
        args (str/join "\n" (mapv :arg completion))]
    (format
      "_%1$s() {
        local -a commands=(%2$s)
        local state line
        _arguments -C '1:command:->cmds' '*::arg:->args'
        case $state in
          cmds) _describe 'command' commands ;;
          args)
            case $line[1] in
              %3$s
            esac
          ;;
        esac
        }
      compdef _%1$s %4$s" file-name cmds args file-name-with-ext)))

;; TODO add support for other shells
(defn completion!
  "Generates and prints Zsh completion scripts for a list of subcommands."
  [subcmds _]
  {:pre [(sequential? subcmds) (every? map? subcmds)]}
  (->> subcmds
       (map transform-subcmd)
       format-completion
       print))

(comment
  (require '[portal.api :as p])
  (add-tap #'p/submit)
  (def p (p/open {:launcher :intellij}))
  (tap> :hello))

(comment
  (exec! "ls" {:lines? true :exit? false})
  (log! "default")
  (log! "default" :error)
  (log! ["This is an error message with an exception" (Exception. "Test Exception")])
  ;; Log messages but Idk how to change  it or execute
  (timbre/log! {:level     :info
                :output-fn (fn [d] (force (:msg_ d)))
                :args      ["This is an info message"]
                ;:msg_ "This is an info message"
                })
  (timbre/log! :warn nil "test error")
  (timbre/log! :warn :f "test error")
  (get (get-properties! "/home/miro/t.pro") "topic")
  (type (get-properties! "/home/miro/t.pro"))
  (type (get-properties! "~/t.pro"))
  ;; apply-style
  (tap> (apply-style " to powinno być czerwone a to czarne " [{" czerwone " "red", "czarne" "black"}]))
  (tap> (apply-style " to powinno być czerwone a to czarne " [" czerwone " "czarne"]))
  (tap> (apply-style " to powinno być domyślne a to czerwone " ["domyślne" {" czerwone " "red"}]))
  (notify! "msg")
  (notify! "msg" "body z style czerwone i domyślne " ["domyślne" {" czerwone " "red"}])
  (dialog! "msg z style czerwone i domyślne " ["domyślne" {" czerwone " "red"}])
  (dialog! "msg z \"bez\" style")
  (notify-error! "error-msg")

  (tap> (rofi-number-input! "test"))
  (tap> (rofi-input!))
  (tap> (rofi-input! {:prompt "changes" :msg "<b>hello</b>"}))
  (print (notify-error! "err \"msg wit\" q"))
  (tap> (rofi-input! {:prompt "changes"}))
  (print (:out (shell {:out :string} "ls -l")))
  (editor! "jakiś tekst2")
  (editor! "/home/miro/t.txt")

  ;; keys bindings
  (tap> (create-keys-bindings {["Alt-j" "opt title" :stop] ["Alt-q" "stop app" :app]}))
  (def user-options {:prompt "Zmienioe ", :width "50px", :multi "", :msg "<b>hello</b>", :keys ""})
  (def user-options {:prompt "Zmienioe ", :width "50px", :multi true, :msg "<b>hello</b>", :keys ""})
  (tap> (combine-options user-options))

  (tap> (create-keys-bindings [["Alt-j" "opt title" :stop] ["Alt-q" "stop app" :app]]))
  ;(def keys [["Alt-j" "opt title" :run ] ["Alt-q" "stop app" :stop ]])
  (rofi-menu! ["a" "b" "c"] {:format \i})
  (tap> (rofi-menu! ["a" "b" "c"]))
  (tap> (rofi-menu! ["a" "b" "c"] {:prompt "Zmienioe ", :width "504px", :multi "-multi-select"}))

  (tap> (rofi-menu! ["a" "b" "c"] {:prompt "Zmienioe ", :width "504px" }))
  (def keys [["Alt-j" "anonymous function" (fn [] (println "fun in keys"))] ["Alt-q" "stop function" :stop]])
  (defn stop-fn [] (println "defined function stop evaluated"))
  (def actions {:stop stop-fn, :run (fn [] (println "function run"))})
  (def user-options {:prompt "Zmienioe ", :width "300px", :multi true, :msg "aaa bbb", :keys keys})
  (let [{:keys [out exit]} (rofi-menu! ["a" "b" "c"] user-options)]
    ((last (get keys exit)))                                ;; evaluate function
    ;; functions in separated map
    (((last (get keys exit)) actions))
    ;(if (fu? (get keys exit)))                              ;; jak chcemy mieszać
    )
  (tap> (rofi-menu! ["a" "b" "c"] user-options))
(rofi-menu! ["a" "ba" "c"] {:prompt "Zmienioe ", :width "504px"
                            :matching "regex" :filter "^"
  :auto-select true  :only-match true :no-custom true})

(rofi-menu! ["a" "ba" "c"] {:prompt "Zmienioe ", :width "504px" :matching "regex" :filter "^" :auto-select true  :only-match true :no-custom true})
(contains? matching-algorithm "normal")
  )
