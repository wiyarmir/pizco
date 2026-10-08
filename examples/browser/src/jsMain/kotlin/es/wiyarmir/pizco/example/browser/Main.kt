package es.wiyarmir.pizco.example.browser

import es.wiyarmir.pizco.Pizco
import kotlinx.browser.document

fun main() {
  val root = document.getElementById("app") ?: return
  root.innerHTML =
    "<p data-testid=\"phase\">idle</p><p data-testid=\"version\">${Pizco.VERSION}</p>"
}
