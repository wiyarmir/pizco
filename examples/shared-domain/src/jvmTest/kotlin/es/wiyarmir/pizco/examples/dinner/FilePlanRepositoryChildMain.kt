package es.wiyarmir.pizco.examples.dinner

import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

object FilePlanRepositoryChildMain {
  @JvmStatic
  fun main(args: Array<String>) {
    val dir = Paths.get(args[0])
    val mode = args[1]
    when (mode) {
      "commit" -> {
        val repository = FilePlanRepository.open(dir)
        runBlocking {
          try {
            repository.commit(
              SaveOperation("child-plan", 0, 3, listOf(RecipeId("veg-chickpea-curry"))),
              "child-key",
              42L,
            )
          } finally {
            repository.close()
          }
        }
        exitProcess(0)
      }
      "open-only" -> {
        try {
          val repository = FilePlanRepository.open(dir)
          runBlocking { repository.close() }
        } catch (e: RepositoryLockedException) {
          System.err.println(e::class.java.name)
          exitProcess(3)
        }
        exitProcess(0)
      }
      else -> {
        System.err.println("unknown mode: $mode")
        exitProcess(1)
      }
    }
  }
}
