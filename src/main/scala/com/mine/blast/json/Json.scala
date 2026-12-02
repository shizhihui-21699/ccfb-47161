package com.mine.blast.json

/**
 * 极简 JSON 值模型 + 递归下降解析器 + 写入器。
 *
 * 本服务刻意不引入 circe/upickle 等第三方依赖：校核服务的输入输出结构固定，
 * 手写编解码可以保证在离线、受限网络环境下 `sbt compile` 即可构建。
 */
sealed trait JsValue {
  def compact: String = JsWriter.compact(this)
  def pretty: String = JsWriter.pretty(this)
}

case object JsNull extends JsValue
final case class JsBool(value: Boolean) extends JsValue
final case class JsNum(value: Double) extends JsValue
final case class JsStr(value: String) extends JsValue
final case class JsArr(value: List[JsValue]) extends JsValue
final case class JsObj(value: List[(String, JsValue)]) extends JsValue

final class JsParseException(message: String) extends RuntimeException(message)

object JsParser {
  def parse(input: String): Either[String, JsValue] =
    try Right(new Parser(input).parseRoot())
    catch { case e: JsParseException => Left(e.getMessage) }

  private final class Parser(input: String) {
    private val n: Int = input.length
    private var pos: Int = 0

    def parseRoot(): JsValue = {
      skipWs()
      if (pos >= n) throw new JsParseException("JSON 解析失败: 输入为空")
      val v = parseValue()
      skipWs()
      if (pos != n) throw new JsParseException(s"JSON 解析失败: 第 ${pos + 1} 个字符附近存在多余内容")
      v
    }

    private def skipWs(): Unit = {
      while (pos < n && {
        val c = input.charAt(pos)
        c == ' ' || c == '\t' || c == '\n' || c == '\r'
      }) pos += 1
    }

    private def peek(): Char =
      if (pos < n) input.charAt(pos)
      else throw new JsParseException("JSON 解析失败: 意外到达输入末尾")

    private def next(): Char = {
      val c = peek()
      pos += 1
      c
    }

    private def parseValue(): JsValue = {
      skipWs()
      if (pos >= n) throw new JsParseException("JSON 解析失败: 缺少值")
      input.charAt(pos) match {
        case '{' => parseObject()
        case '[' => parseArray()
        case '"' => JsStr(parseString())
        case 't' | 'f' => parseBool()
        case 'n' => parseNull()
        case c if c == '-' || c.isDigit => JsNum(parseNumber())
        case c => throw new JsParseException(s"JSON 解析失败: 非法字符 '$c' (位置 $pos)")
      }
    }

    private def parseObject(): JsObj = {
      next() // 消耗 '{'
      val fields = scala.collection.mutable.ListBuffer[(String, JsValue)]()
      skipWs()
      if (peek() == '}') { next(); return JsObj(fields.toList) }
      while (true) {
        skipWs()
        if (peek() != '"') throw new JsParseException(s"JSON 对象的键必须是字符串 (位置 $pos)")
        val key = parseString()
        skipWs()
        if (peek() != ':') throw new JsParseException(s"JSON 对象键 '$key' 后缺少 ':' (位置 $pos)")
        next()
        val value = parseValue()
        fields += key -> value
        skipWs()
        peek() match {
          case ',' => next()
          case '}' => next(); return JsObj(fields.toList)
          case c => throw new JsParseException(s"JSON 对象中期望 ',' 或 '}', 实际为 '$c' (位置 $pos)")
        }
      }
      throw new JsParseException("unreachable")
    }

    private def parseArray(): JsArr = {
      next() // 消耗 '['
      val items = scala.collection.mutable.ListBuffer[JsValue]()
      skipWs()
      if (peek() == ']') { next(); return JsArr(items.toList) }
      while (true) {
        items += parseValue()
        skipWs()
        peek() match {
          case ',' => next()
          case ']' => next(); return JsArr(items.toList)
          case c => throw new JsParseException(s"JSON 数组中期望 ',' 或 ']', 实际为 '$c' (位置 $pos)")
        }
      }
      throw new JsParseException("unreachable")
    }

    private def parseBool(): JsBool = {
      if (input.startsWith("true", pos)) { pos += 4; JsBool(true) }
      else if (input.startsWith("false", pos)) { pos += 5; JsBool(false) }
      else throw new JsParseException(s"JSON 解析失败: 非法字面量 (位置 $pos)")
    }

    private def parseNull(): JsNull.type = {
      if (input.startsWith("null", pos)) { pos += 4; JsNull }
      else throw new JsParseException(s"JSON 解析失败: 非法字面量 (位置 $pos)")
    }

    private def parseNumber(): Double = {
      val start = pos
      while (pos < n && "+-0123456789.eE".indexOf(input.charAt(pos)) >= 0) pos += 1
      val raw = input.substring(start, pos)
      try raw.toDouble
      catch { case _: NumberFormatException => throw new JsParseException(s"JSON 解析失败: 非法数字 '$raw'") }
    }

    private def parseString(): String = {
      if (peek() != '"') throw new JsParseException("JSON 字符串必须以 '\"' 开始")
      next() // 消耗开引号
      val sb = new StringBuilder
      while (true) {
        if (pos >= n) throw new JsParseException("JSON 字符串未闭合")
        val c = next()
        if (c == '"') return sb.toString
        else if (c == '\\') {
          if (pos >= n) throw new JsParseException("JSON 转义未闭合")
          val esc = next()
          esc match {
            case '"' => sb.append('"')
            case '\\' => sb.append('\\')
            case '/' => sb.append('/')
            case 'b' => sb.append('\b')
            case 'f' => sb.append('\f')
            case 'n' => sb.append('\n')
            case 'r' => sb.append('\r')
            case 't' => sb.append('\t')
            case 'u' => sb.append(parseUnicodeEscape().toChar)
            case other => throw new JsParseException(s"JSON 非法转义字符 '\\$other'")
          }
        } else sb.append(c)
      }
      throw new JsParseException("unreachable")
    }

    private def parseUnicodeEscape(): Int = {
      if (pos + 4 > n) throw new JsParseException("JSON \\u 转义缺少 4 位十六进制数")
      val hex = input.substring(pos, pos + 4)
      pos += 4
      try Integer.parseInt(hex, 16)
      catch { case _: NumberFormatException => throw new JsParseException(s"JSON 非法 unicode 转义 \\u$hex") }
    }
  }
}

object JsWriter {
  def compact(value: JsValue): String = render(value, 0, pretty = false)
  def pretty(value: JsValue): String = render(value, 0, pretty = true)

  private def render(v: JsValue, indent: Int, pretty: Boolean): String = {
    val pad = if (pretty) "  " * indent else ""
    val nl = if (pretty) "\n" else ""
    v match {
      case JsNull => "null"
      case JsBool(b) => b.toString
      case JsNum(d) => formatNumber(d)
      case JsStr(s) => "\"" + escape(s) + "\""
      case JsArr(items) =>
        if (items.isEmpty) "[]"
        else {
          val body = items.map(it => "  " * (indent + 1) + render(it, indent + 1, pretty)).mkString("," + nl)
          s"[$nl$body$nl$pad]"
        }
      case JsObj(fields) =>
        if (fields.isEmpty) "{}"
        else {
          val body = fields.map { case (k, vv) =>
            "  " * (indent + 1) + "\"" + escape(k) + "\":" + (if (pretty) " " else "") + render(vv, indent + 1, pretty)
          }.mkString("," + nl)
          s"{$nl$body$nl$pad}"
        }
    }
  }

  private def formatNumber(d: Double): String = {
    if (d.isNaN || d.isInfinite) "null"
    else if (d == d.longValue && math.abs(d) < 1e15) d.longValue.toString
    else d.toString
  }

  def escape(s: String): String = {
    val sb = new StringBuilder(s.length + 8)
    var i = 0
    while (i < s.length) {
      val c = s.charAt(i)
      c match {
        case '"' => sb.append("\\\"")
        case '\\' => sb.append("\\\\")
        case '\b' => sb.append("\\b")
        case '\f' => sb.append("\\f")
        case '\n' => sb.append("\\n")
        case '\r' => sb.append("\\r")
        case '\t' => sb.append("\\t")
        case _ if c < 0x20 => sb.append(f"\\u${c.toInt}%04x")
        case _ => sb.append(c)
      }
      i += 1
    }
    sb.toString
  }
}

/** 取值辅助：所有提取均为 Option，缺字段时由 Protocol 层给出带上下文的错误。 */
object Js {
  def fields(v: JsValue): List[(String, JsValue)] = v match {
    case JsObj(fs) => fs
    case other => throw new IllegalArgumentException(s"期望 JSON 对象, 实际为 ${other.getClass.getSimpleName}")
  }

  def get(v: JsValue, key: String): Option[JsValue] =
    fields(v).collectFirst { case (k, x) if k == key => x }

  def obj(v: JsValue, key: String): Option[JsObj] = get(v, key).collect { case o: JsObj => o }
  def arr(v: JsValue, key: String): Option[List[JsValue]] = get(v, key).collect { case JsArr(xs) => xs }
  def str(v: JsValue, key: String): Option[String] = get(v, key).collect { case JsStr(s) => s }
  def num(v: JsValue, key: String): Option[Double] = get(v, key).collect { case JsNum(x) => x }
  def int(v: JsValue, key: String): Option[Int] = num(v, key).map(_.toInt)
  def bool(v: JsValue, key: String): Option[Boolean] = get(v, key).collect { case JsBool(b) => b }

  def strOr(v: JsValue, key: String, default: String): String = str(v, key).getOrElse(default)
  def dblOr(v: JsValue, key: String, default: Double): Double = num(v, key).getOrElse(default)
  def intOr(v: JsValue, key: String, default: Int): Int = int(v, key).getOrElse(default)
  def boolOr(v: JsValue, key: String, default: Boolean): Boolean = bool(v, key).getOrElse(default)

  /** 把 Double 四舍五入到 digits 位，避免报告里出现 0.30000000000000004。 */
  def round(d: Double, digits: Int = 3): Double = {
    if (d.isNaN || d.isInfinite) d
    else {
      val p = math.pow(10, digits)
      math.rint(d * p) / p
    }
  }
}
