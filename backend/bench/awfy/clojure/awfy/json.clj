;; Port of Are We Fast Yet's Json (benchmarks/Java/src/Json.java and json/; Copyright (c) 2015
;; Stefan Marr and Copyright (c) 2013, 2015 EclipseSource (minimal-json), MIT License, see
;; ../../LICENSE): a JSON parser that reads its input one-character strings at a time.
(ns awfy.json
  (:require [awfy.som :as som]
            [awfy.json-data :as data]
            [awfy.benchmark :as b])
  (:import [awfy.som Vector]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(definterface IJsonValue
  (^boolean isObject [])
  (^boolean isArray [])
  (asObject [])
  (asArray []))

(definterface IJsonArray
  (add [value])
  (^long size [])
  (get [^long index]))

(deftype JsonArray [^Vector values]
  IJsonValue
  (isObject [_] false)
  (isArray [_] true)
  (asObject [this] (throw (UnsupportedOperationException. (str "Not an object: " this))))
  (asArray [this] this)
  IJsonArray
  (add [this value]
    (when (nil? value)
      (throw (NullPointerException. "value is null")))
    (.append values value)
    this)
  (size [_] (.size values))
  (get [_ index] (.at values index)))

(deftype JsonLiteral [^String value ^boolean null? ^boolean true? ^boolean false?]
  IJsonValue
  (isObject [_] false)
  (isArray [_] false)
  (asObject [this] (throw (UnsupportedOperationException. (str "Not an object: " this))))
  (asArray [this] (throw (UnsupportedOperationException. (str "Not an array: " this))))
  Object
  (toString [_] value))

(defn- literal [^String value]
  (JsonLiteral. value (= "null" value) (= "true" value) (= "false" value)))

(def ^:private json-null (literal "null"))
(def ^:private json-true (literal "true"))
(def ^:private json-false (literal "false"))

(deftype JsonNumber [^String string]
  IJsonValue
  (isObject [_] false)
  (isArray [_] false)
  (asObject [this] (throw (UnsupportedOperationException. (str "Not an object: " this))))
  (asArray [this] (throw (UnsupportedOperationException. (str "Not an array: " this))))
  Object
  (toString [_] string))

(deftype JsonString [^String string]
  IJsonValue
  (isObject [_] false)
  (isArray [_] false)
  (asObject [this] (throw (UnsupportedOperationException. (str "Not an object: " this))))
  (asArray [this] (throw (UnsupportedOperationException. (str "Not an array: " this)))))

;; JsonObject's HashIndexTable
(defn- hash-slot-for ^long [^ints table ^String element]
  (bit-and (* (.length element) 1402589) (dec (alength table))))

(defn- table-add [^ints table ^String name ^long index]
  (let [slot (hash-slot-for table name)]
    (aset table slot (int (if (< index 0xff) (bit-and (inc index) 0xff) 0)))))

(defn- table-get ^long [^ints table ^String name]
  (dec (bit-and (aget table (hash-slot-for table name)) 0xff)))

(definterface IJsonObject
  (add [^String name value])
  (get [^String name])
  (^long size []))

(deftype JsonObject [^Vector names ^Vector values ^ints table]
  IJsonValue
  (isObject [_] true)
  (isArray [_] false)
  (asObject [this] this)
  (asArray [this] (throw (UnsupportedOperationException. (str "Not an array: " this))))
  IJsonObject
  (add [this name value]
    (when (nil? name)
      (throw (NullPointerException. "name is null")))
    (when (nil? value)
      (throw (NullPointerException. "value is null")))
    (table-add table name (.size names))
    (.append names name)
    (.append values value)
    this)
  (get [_ name]
    (when (nil? name)
      (throw (NullPointerException. "name is null")))
    (let [index (table-get table name)]
      ;; indexOf: as Java's, only the table's index
      (when-not (and (not (== index -1)) (= name (.at names index)))
        (throw (UnsupportedOperationException. "not implemented")))
      (.at values index)))
  (size [_] (.size names)))

(defn- json-object ^JsonObject [] (JsonObject. (som/vector) (som/vector) (int-array 32)))

(definterface IParser
  (parse [])
  (readValue [])
  (readArray [])
  (readObject [])
  (^String readName [])
  (readRequiredChar [^String ch])
  (^String readStringInternal [])
  (readEscape [])
  (readNumber [])
  (^boolean readFraction [])
  (^boolean readExponent [])
  (^boolean readChar [^String ch])
  (^boolean readDigit [])
  (skipWhiteSpace [])
  (read [])
  (startCapture [])
  (pauseCapture [])
  (^String endCapture [])
  (expected [^String expected])
  (error [^String message])
  (^boolean isWhiteSpace [])
  (^boolean isDigit [])
  (^boolean isEndOfText []))

(deftype Parser [^String input ^:unsynchronized-mutable ^long index ^:unsynchronized-mutable ^long line
                 ^:unsynchronized-mutable ^long column ^:unsynchronized-mutable ^String current
                 ^:unsynchronized-mutable ^String capture-buffer ^:unsynchronized-mutable ^long capture-start]
  IParser
  (parse [this]
    (.read this)
    (.skipWhiteSpace this)
    (let [result (.readValue this)]
      (.skipWhiteSpace this)
      (when-not (.isEndOfText this)
        (throw (.error this "Unexpected character")))
      result))
  (readValue [this]
    (case current
      "n" (do (.read this) (.readRequiredChar this "u") (.readRequiredChar this "l") (.readRequiredChar this "l")
              json-null)
      "t" (do (.read this) (.readRequiredChar this "r") (.readRequiredChar this "u") (.readRequiredChar this "e")
              json-true)
      "f" (do (.read this) (.readRequiredChar this "a") (.readRequiredChar this "l") (.readRequiredChar this "s")
              (.readRequiredChar this "e")
              json-false)
      "\"" (JsonString. (.readStringInternal this))
      "[" (.readArray this)
      "{" (.readObject this)
      ("-" "0" "1" "2" "3" "4" "5" "6" "7" "8" "9") (.readNumber this)
      (throw (.expected this "value"))))
  (readArray [this]
    (.read this)
    (let [array (JsonArray. (som/vector))]
      (.skipWhiteSpace this)
      (if (.readChar this "]")
        array
        (do (loop []
              (.skipWhiteSpace this)
              (.add array (.readValue this))
              (.skipWhiteSpace this)
              (when (.readChar this ",")
                (recur)))
            (when-not (.readChar this "]")
              (throw (.expected this "',' or ']'")))
            array))))
  (readObject [this]
    (.read this)
    (let [object (json-object)]
      (.skipWhiteSpace this)
      (if (.readChar this "}")
        object
        (do (loop []
              (.skipWhiteSpace this)
              (let [name (.readName this)]
                (.skipWhiteSpace this)
                (when-not (.readChar this ":")
                  (throw (.expected this "':'")))
                (.skipWhiteSpace this)
                (.add object name (.readValue this))
                (.skipWhiteSpace this)
                (when (.readChar this ",")
                  (recur))))
            (when-not (.readChar this "}")
              (throw (.expected this "',' or '}'")))
            object))))
  (readName [this]
    (when-not (.equals current "\"")
      (throw (.expected this "name")))
    (.readStringInternal this))
  (readRequiredChar [this ch]
    (when-not (.readChar this ch)
      (throw (.expected this (str "'" ch "'")))))
  (readStringInternal [this]
    (.read this)
    (.startCapture this)
    (while (not (.equals current "\""))
      (if (.equals current "\\")
        (do (.pauseCapture this)
            (.readEscape this)
            (.startCapture this))
        (.read this)))
    (let [string (.endCapture this)]
      (.read this)
      string))
  (readEscape [this]
    (.read this)
    (set! capture-buffer
          (str capture-buffer
               (case current
                 ("\"" "/" "\\") current
                 "b" "\b"
                 "f" "\f"
                 "n" "\n"
                 "r" "\r"
                 "t" "\t"
                 (throw (.expected this "valid escape sequence")))))
    (.read this))
  (readNumber [this]
    (.startCapture this)
    (.readChar this "-")
    (let [first-digit current]
      (when-not (.readDigit this)
        (throw (.expected this "digit")))
      (when-not (.equals first-digit "0")
        (while (.readDigit this))))
    (.readFraction this)
    (.readExponent this)
    (JsonNumber. (.endCapture this)))
  (readFraction [this]
    (if-not (.readChar this ".")
      false
      (do (when-not (.readDigit this)
            (throw (.expected this "digit")))
          (while (.readDigit this))
          true)))
  (readExponent [this]
    (if (and (not (.readChar this "e")) (not (.readChar this "E")))
      false
      (do (when-not (.readChar this "+")
            (.readChar this "-"))
          (when-not (.readDigit this)
            (throw (.expected this "digit")))
          (while (.readDigit this))
          true)))
  (readChar [this ch]
    (if-not (.equals ch current)
      false
      (do (.read this) true)))
  (readDigit [this]
    (if-not (.isDigit this)
      false
      (do (.read this) true)))
  (skipWhiteSpace [this]
    (while (.isWhiteSpace this)
      (.read this)))
  (read [_]
    (when (.equals "\n" current)
      (set! line (inc line))
      (set! column 0))
    (set! index (inc index))
    (set! current (when (< index (.length input))
                    (.substring input (int index) (int (inc index)))))
    nil)
  (startCapture [_] (set! capture-start index) nil)
  (pauseCapture [_]
    (let [end (if (nil? current) index (dec index))]
      (set! capture-buffer (str capture-buffer (.substring input (int capture-start) (int (inc end)))))
      (set! capture-start -1))
    nil)
  (endCapture [_]
    (let [end (if (nil? current) index (dec index))
          captured (if (.equals "" capture-buffer)
                     (.substring input (int capture-start) (int (inc end)))
                     (do (set! capture-buffer (str capture-buffer (.substring input (int capture-start) (int (inc end)))))
                         (let [captured capture-buffer]
                           (set! capture-buffer "")
                           captured)))]
      (set! capture-start -1)
      captured))
  (expected [this expected]
    (if (.isEndOfText this)
      (.error this "Unexpected end of input")
      (.error this (str "Expected " expected))))
  (error [_ message]
    (RuntimeException. (str message " at " line ":" (dec column))))
  (isWhiteSpace [_]
    (or (.equals " " current) (.equals "\t" current) (.equals "\n" current) (.equals "\r" current)))
  (isDigit [_]
    (or (.equals "0" current) (.equals "1" current) (.equals "2" current) (.equals "3" current)
        (.equals "4" current) (.equals "5" current) (.equals "6" current) (.equals "7" current)
        (.equals "8" current) (.equals "9" current)))
  (isEndOfText [_] (nil? current)))

(defn- benchmark []
  (.parse (Parser. data/rap-benchmark-minified -1 1 0 nil "" -1)))

(defn- verify-result [result]
  (let [^IJsonValue result result]
    (and (.isObject result)
         (.isObject ^IJsonValue (.get ^JsonObject (.asObject result) "head"))
         (.isArray ^IJsonValue (.get ^JsonObject (.asObject result) "operations"))
         (== 156 (.size ^JsonArray (.asArray ^IJsonValue (.get ^JsonObject (.asObject result) "operations")))))))

(defn make [] (b/inner-loop benchmark verify-result))
