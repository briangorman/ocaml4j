// Port of Are We Fast Yet's Json (benchmarks/Java/src/Json.java and json/; Copyright (c) 2015
// Stefan Marr and Copyright (c) 2013, 2015 EclipseSource (minimal-json), MIT License, see
// ../LICENSE): a JSON parser that reads its input one-character strings at a time.
package awfy

import awfy.som.{NotImplemented, Vector}

package json {
  final class ParseException(message: String, val offset: Int, val line: Int, val column: Int)
      extends RuntimeException(message + " at " + line + ":" + column)

  abstract class JsonValue {
    def isObject: Boolean = false
    def isArray: Boolean = false
    def isNumber: Boolean = false
    def isString: Boolean = false
    def isBoolean: Boolean = false
    def isTrue: Boolean = false
    def isFalse: Boolean = false
    def isNull: Boolean = false
    def asObject: JsonObject = throw new UnsupportedOperationException("Not an object: " + toString)
    def asArray: JsonArray = throw new UnsupportedOperationException("Not an array: " + toString)
  }

  final class JsonArray extends JsonValue {
    private val values = new Vector[JsonValue]()

    def add(value: JsonValue): JsonArray = {
      if (value == null) {
        throw new NullPointerException("value is null")
      }
      values.append(value)
      this
    }

    def size(): Int = values.size()
    def get(index: Int): JsonValue = values.at(index)
    override def isArray: Boolean = true
    override def asArray: JsonArray = this
  }

  object JsonLiteral {
    val NULL: JsonValue = new JsonLiteral("null")
    val TRUE: JsonValue = new JsonLiteral("true")
    val FALSE: JsonValue = new JsonLiteral("false")
  }

  final class JsonLiteral private (private val value: String) extends JsonValue {
    private val isNull_ = "null" == value
    private val isTrue_ = "true" == value
    private val isFalse_ = "false" == value

    override def toString: String = value
    override def isNull: Boolean = isNull_
    override def isTrue: Boolean = isTrue_
    override def isFalse: Boolean = isFalse_
    override def isBoolean: Boolean = isTrue_ || isFalse_
  }

  final class JsonNumber(private val string: String) extends JsonValue {
    if (string == null) {
      throw new NullPointerException("string is null")
    }

    override def toString: String = string
    override def isNumber: Boolean = true
  }

  final class JsonString(private val string: String) extends JsonValue {
    override def isString: Boolean = true
  }

  final class HashIndexTable {
    private val hashTable = new Array[Int](32)

    def add(name: String, index: Int): Unit = {
      val slot = hashSlotFor(name)
      if (index < 0xff) {
        hashTable(slot) = (index + 1) & 0xff
      } else {
        hashTable(slot) = 0
      }
    }

    def get(name: String): Int = {
      val slot = hashSlotFor(name)
      (hashTable(slot) & 0xff) - 1
    }

    private def stringHash(s: String): Int = s.length() * 1402589
    private def hashSlotFor(element: String): Int = stringHash(element) & hashTable.length - 1
  }

  final class JsonObject extends JsonValue {
    private val names = new Vector[String]()
    private val values = new Vector[JsonValue]()
    private val table = new HashIndexTable()

    def add(name: String, value: JsonValue): JsonObject = {
      if (name == null) {
        throw new NullPointerException("name is null")
      }
      if (value == null) {
        throw new NullPointerException("value is null")
      }
      table.add(name, names.size())
      names.append(name)
      values.append(value)
      this
    }

    def get(name: String): JsonValue = {
      if (name == null) {
        throw new NullPointerException("name is null")
      }
      val index = indexOf(name)
      if (index == -1) null else values.at(index)
    }

    def size(): Int = names.size()
    def isEmpty: Boolean = names.isEmpty
    override def isObject: Boolean = true
    override def asObject: JsonObject = this

    private def indexOf(name: String): Int = {
      val index = table.get(name)
      if (index != -1 && name == names.at(index)) {
        return index
      }
      throw new NotImplemented
    }
  }

  final class JsonPureStringParser(private val input: String) {
    private var index = -1
    private var line = 1
    private var column = 0
    private var current: String = null
    private var captureBuffer = ""
    private var captureStart = -1

    def parse(): JsonValue = {
      read()
      skipWhiteSpace()
      val result = readValue()
      skipWhiteSpace()
      if (!isEndOfText) {
        throw error("Unexpected character")
      }
      result
    }

    private def readValue(): JsonValue = current match {
      case "n"  => readNull()
      case "t"  => readTrue()
      case "f"  => readFalse()
      case "\"" => readString()
      case "["  => readArray()
      case "{"  => readObject()
      case "-" | "0" | "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9" => readNumber()
      case _    => throw expected("value")
    }

    private def readArray(): JsonArray = {
      read()
      val array = new JsonArray()
      skipWhiteSpace()
      if (readChar("]")) {
        return array
      }
      while ({
        skipWhiteSpace()
        array.add(readValue())
        skipWhiteSpace()
        readChar(",")
      }) ()
      if (!readChar("]")) {
        throw expected("',' or ']'")
      }
      array
    }

    private def readObject(): JsonObject = {
      read()
      val obj = new JsonObject()
      skipWhiteSpace()
      if (readChar("}")) {
        return obj
      }
      while ({
        skipWhiteSpace()
        val name = readName()
        skipWhiteSpace()
        if (!readChar(":")) {
          throw expected("':'")
        }
        skipWhiteSpace()
        obj.add(name, readValue())
        skipWhiteSpace()
        readChar(",")
      }) ()
      if (!readChar("}")) {
        throw expected("',' or '}'")
      }
      obj
    }

    private def readName(): String = {
      if (current != "\"") {
        throw expected("name")
      }
      readStringInternal()
    }

    private def readNull(): JsonValue = {
      read()
      readRequiredChar("u")
      readRequiredChar("l")
      readRequiredChar("l")
      JsonLiteral.NULL
    }

    private def readTrue(): JsonValue = {
      read()
      readRequiredChar("r")
      readRequiredChar("u")
      readRequiredChar("e")
      JsonLiteral.TRUE
    }

    private def readFalse(): JsonValue = {
      read()
      readRequiredChar("a")
      readRequiredChar("l")
      readRequiredChar("s")
      readRequiredChar("e")
      JsonLiteral.FALSE
    }

    private def readRequiredChar(ch: String): Unit = {
      if (!readChar(ch)) {
        throw expected("'" + ch + "'")
      }
    }

    private def readString(): JsonValue = new JsonString(readStringInternal())

    private def readStringInternal(): String = {
      read()
      startCapture()
      while (current != "\"") {
        if (current == "\\") {
          pauseCapture()
          readEscape()
          startCapture()
        } else {
          read()
        }
      }
      val string = endCapture()
      read()
      string
    }

    private def readEscape(): Unit = {
      read()
      current match {
        case "\"" | "/" | "\\" => captureBuffer += current
        case "b" => captureBuffer += "\b"
        case "f" => captureBuffer += "\f"
        case "n" => captureBuffer += "\n"
        case "r" => captureBuffer += "\r"
        case "t" => captureBuffer += "\t"
        case _   => throw expected("valid escape sequence")
      }
      read()
    }

    private def readNumber(): JsonValue = {
      startCapture()
      readChar("-")
      val firstDigit = current
      if (!readDigit()) {
        throw expected("digit")
      }
      if (firstDigit != "0") {
        while (readDigit()) {}
      }
      readFraction()
      readExponent()
      new JsonNumber(endCapture())
    }

    private def readFraction(): Boolean = {
      if (!readChar(".")) {
        return false
      }
      if (!readDigit()) {
        throw expected("digit")
      }
      while (readDigit()) {}
      true
    }

    private def readExponent(): Boolean = {
      if (!readChar("e") && !readChar("E")) {
        return false
      }
      if (!readChar("+")) {
        readChar("-")
      }
      if (!readDigit()) {
        throw expected("digit")
      }
      while (readDigit()) {}
      true
    }

    private def readChar(ch: String): Boolean = {
      if (current != ch) {
        return false
      }
      read()
      true
    }

    private def readDigit(): Boolean = {
      if (!isDigit) {
        return false
      }
      read()
      true
    }

    private def skipWhiteSpace(): Unit = {
      while (isWhiteSpace) {
        read()
      }
    }

    private def read(): Unit = {
      if ("\n" == current) {
        line += 1
        column = 0
      }
      index += 1
      if (index < input.length()) {
        current = input.substring(index, index + 1)
      } else {
        current = null
      }
    }

    private def startCapture(): Unit = captureStart = index

    private def pauseCapture(): Unit = {
      val end = if (current == null) index else index - 1
      captureBuffer += input.substring(captureStart, end + 1)
      captureStart = -1
    }

    private def endCapture(): String = {
      val end = if (current == null) index else index - 1
      var captured: String = null
      if ("" == captureBuffer) {
        captured = input.substring(captureStart, end + 1)
      } else {
        captureBuffer += input.substring(captureStart, end + 1)
        captured = captureBuffer
        captureBuffer = ""
      }
      captureStart = -1
      captured
    }

    private def expected(expected: String): ParseException = {
      if (isEndOfText) {
        return error("Unexpected end of input")
      }
      error("Expected " + expected)
    }

    private def error(message: String): ParseException = new ParseException(message, index, line, column - 1)

    private def isWhiteSpace: Boolean = " " == current || "\t" == current || "\n" == current || "\r" == current

    private def isDigit: Boolean =
      "0" == current || "1" == current || "2" == current || "3" == current || "4" == current ||
        "5" == current || "6" == current || "7" == current || "8" == current || "9" == current

    private def isEndOfText: Boolean = current == null
  }
}

final class Json extends Benchmark {
  override def benchmark(): Any = new json.JsonPureStringParser(json.JsonData.rapBenchmarkMinified).parse()

  override def verifyResult(r: Any): Boolean = {
    val result = r.asInstanceOf[json.JsonValue]
    if (!result.isObject) { return false }
    if (!result.asObject.get("head").isObject) { return false }
    if (!result.asObject.get("operations").isArray) { return false }
    result.asObject.get("operations").asArray.size() == 156
  }
}
