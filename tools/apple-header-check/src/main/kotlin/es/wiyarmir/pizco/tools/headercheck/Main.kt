package es.wiyarmir.pizco.tools.headercheck

import java.io.File
import kotlin.system.exitProcess

fun main(args: Array<String>) {
  if (args.size != 2) {
    System.err.println("usage: apple-header-check <header.h> <exported-symbols.txt>")
    exitProcess(2)
  }
  val header = File(args[0])
  val allowListFile = File(args[1])
  val violations =
    HeaderCheck.run(header.readText(), HeaderCheck.parseAllowList(allowListFile.readText()))
  if (violations.isEmpty()) {
    println("apple-header-check: ${header.path} matches ${allowListFile.path}")
    return
  }
  println("apple-header-check: ${violations.size} violation(s) in ${header.path}")
  violations.forEach { println(it) }
  exitProcess(1)
}
