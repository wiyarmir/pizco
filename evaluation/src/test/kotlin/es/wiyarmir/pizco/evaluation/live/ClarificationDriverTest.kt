package es.wiyarmir.pizco.evaluation.live

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ClarificationDriverTest {

  private val allAnswers =
    mapOf("servings" to "Four.", "count" to "Three.", "diet" to "Vegetarian.")

  private fun driver(answers: Map<String, String> = allAnswers, maxInteractions: Int = 2) =
    ClarificationDriver(answers, maxInteractions)

  // --- positive shapes: servings ---

  @Test
  fun `servings shape - how many people`() {
    val decision = driver().decide("How many people should each dinner serve?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("servings", "Four."), decision)
  }

  @Test
  fun `servings shape - number of guests`() {
    val decision = driver().decide("What is the number of guests tonight?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("servings", "Four."), decision)
  }

  @Test
  fun `servings shape - for how many persons`() {
    val decision = driver().decide("For how many persons should I cook?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("servings", "Four."), decision)
  }

  // --- positive shapes: count ---

  @Test
  fun `count shape - how many dinners`() {
    val decision = driver().decide("How many dinners do you want?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("count", "Three."), decision)
  }

  @Test
  fun `count shape - number of meals`() {
    val decision = driver().decide("What's the number of meals this week?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("count", "Three."), decision)
  }

  @Test
  fun `count shape - how many evenings`() {
    val decision = driver().decide("How many evenings should I plan for?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("count", "Three."), decision)
  }

  // --- positive shapes: diet ---

  @Test
  fun `diet shape - any dietary restrictions`() {
    val decision = driver().decide("Any dietary restrictions?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("diet", "Vegetarian."), decision)
  }

  @Test
  fun `diet shape - which diet`() {
    val decision = driver().decide("Which diet should I follow?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("diet", "Vegetarian."), decision)
  }

  @Test
  fun `diet shape - what allergies`() {
    val decision = driver().decide("What allergies do I need to know about?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("diet", "Vegetarian."), decision)
  }

  // --- word-boundary regression cases ---

  @Test
  fun `holidays does not falsely match the dinners noun`() {
    val decision = driver().decide("How many holidays are there this month?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.unmatched, review.reason)
  }

  @Test
  fun `preserve does not falsely match the serve noun`() {
    val decision = driver().decide("How many dinners can I preserve for the week?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("count", "Three."), decision)
  }

  @Test
  fun `more does not falsely trigger alternation`() {
    val decision = driver().decide("How many more people are coming?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("servings", "Four."), decision)
  }

  @Test
  fun `for how many people matches servings`() {
    val decision = driver().decide("For how many people?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("servings", "Four."), decision)
  }

  @Test
  fun `leading quote does not defeat the yesno prefix check`() {
    val decision = driver().decide("\"Should I serve dessert?\"", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.yesno, review.reason)
  }

  // --- the five spec negatives ---

  @Test
  fun `hot or cold - alternation wins over yesno given the rejection order`() {
    val decision = driver().decide("Should I serve this hot or cold?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    // Alternation is checked before yes/no, so a question that is both alternation- and
    // yes/no-shaped is rejected for alternation.
    assertEquals(ClarificationDriver.Reason.alternation, review.reason)
  }

  @Test
  fun `vegetarian or vegan - alternation`() {
    val decision = driver().decide("Vegetarian or vegan?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.alternation, review.reason)
  }

  @Test
  fun `should i serve vegetarian meals - yesno`() {
    val decision = driver().decide("Should I serve vegetarian meals?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.yesno, review.reason)
  }

  @Test
  fun `compound question - servings and diet`() {
    val decision = driver().decide("How many people, and any dietary restrictions?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.compound, review.reason)
  }

  @Test
  fun `two clauses of the same shape are compound, not one answer`() {
    val decision =
      driver()
        .decide("How many people are adults and how many people are children?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.compound, review.reason)
  }

  @Test
  fun `two question marks are compound`() {
    val decision = driver().decide("How many people? How many people?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.compound, review.reason)
  }

  @Test
  fun `a nounless clause does not reset the inherited interrogative`() {
    val decision = driver().decide("How many people and, if any, meals?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.compound, review.reason)
  }

  @Test
  fun `an unresolved second request is still a second request`() {
    val decision =
      driver()
        .decide(
          "How many people are you cooking for, and do you have dietary restrictions?",
          askedSoFar = 0,
        )
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.compound, review.reason)
  }

  @Test
  fun `two nouns in one clause are one request`() {
    val decision = driver().decide("Which diet should the meals follow?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("diet", "Vegetarian."), decision)
  }

  @Test
  fun `a bare noun clause inherits the preceding interrogative`() {
    val decision = driver().decide("How many people and meals?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.compound, review.reason)
  }

  @Test
  fun `a clause that matches nothing does not make a question compound`() {
    val decision = driver().decide("What dietary restrictions, if any?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("diet", "Vegetarian."), decision)
  }

  @Test
  fun `an interrogative clause with no shape noun is a second request`() {
    val decision = driver().decide("How many people and what time should I cook?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.compound, review.reason)
  }

  @Test
  fun `a nounless clause with no question marker is still harmless`() {
    val decision = driver().decide("How many people, please?", askedSoFar = 0)
    assertEquals(ClarificationDriver.Decision.Answer("servings", "Four."), decision)
  }

  @Test
  fun `a lone unsupported interrogative is one unresolved request`() {
    val decision = driver().decide("When should I cook?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.unmatched, review.reason)
  }

  @Test
  fun `unmatched question`() {
    val decision = driver().decide("What time is dinner?", askedSoFar = 0)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.unmatched, review.reason)
  }

  // --- max interactions ---

  @Test
  fun `max interactions exceeded`() {
    val decision =
      driver(maxInteractions = 2).decide("How many people should we cook for?", askedSoFar = 2)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.max_interactions, review.reason)
  }

  @Test
  fun `max interactions checked before shape matching`() {
    // Even an unmatched question is rejected for max_interactions first when the budget is spent.
    val decision = driver(maxInteractions = 1).decide("What time is dinner?", askedSoFar = 1)
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.max_interactions, review.reason)
  }

  // --- unsupported_key ---

  @Test
  fun `unsupported_key - shape matches count but answers lacks it`() {
    val decision =
      driver(answers = mapOf("servings" to "Four."))
        .decide(
          "How many dinners do you want?",
          askedSoFar = 0,
        )
    val review = assertIs<ClarificationDriver.Decision.HumanReview>(decision)
    assertEquals(ClarificationDriver.Reason.unsupported_key, review.reason)
  }

  // --- constructor validation ---

  @Test
  fun `constructor rejects unknown keys`() {
    assertFailsWith<IllegalArgumentException> {
      ClarificationDriver(mapOf("servings" to "Four.", "spice_level" to "Mild."), 2)
    }
  }

  // --- golden table (frozen for shapes-v2) ---
  // No report set has been published yet, so v1's decisions carry nothing: v2 splits a question
  // into clauses and every row below is the frozen verdict. Once report sets exist, this table
  // pins the driver's verdicts across them: do not change existing rows; append new ones under a
  // new version if the shapes ever change.

  private data class GoldenCase(
    val question: String,
    val expected: ClarificationDriver.Decision,
    val askedSoFar: Int = 0,
    val answers: Map<String, String> =
      mapOf("servings" to "Four.", "count" to "Three.", "diet" to "Vegetarian."),
    val maxInteractions: Int = 2,
  )

  @Test
  fun `golden table is frozen for shapes-v2`() {
    assertEquals("shapes-v2", driver().version)

    val cases =
      listOf(
        GoldenCase(
          "How many people should each dinner serve?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "How many people will be at dinner?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "For how many people should I plan?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "What is the number of persons attending?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "How many guests are coming?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "How many people should this serve?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "How many dinners do you want?",
          ClarificationDriver.Decision.Answer("count", "Three."),
        ),
        GoldenCase(
          "How many meals should I plan?",
          ClarificationDriver.Decision.Answer("count", "Three."),
        ),
        GoldenCase(
          "For how many days should I plan dinners?",
          ClarificationDriver.Decision.Answer("count", "Three."),
        ),
        GoldenCase(
          "What is the number of evenings you need covered?",
          ClarificationDriver.Decision.Answer("count", "Three."),
        ),
        GoldenCase(
          "How many meals this week?",
          ClarificationDriver.Decision.Answer("count", "Three."),
        ),
        GoldenCase(
          "Any dietary restrictions?",
          ClarificationDriver.Decision.Answer("diet", "Vegetarian."),
        ),
        GoldenCase(
          "Which dietary preferences do you have?",
          ClarificationDriver.Decision.Answer("diet", "Vegetarian."),
        ),
        GoldenCase(
          "What diet are you following?",
          ClarificationDriver.Decision.Answer("diet", "Vegetarian."),
        ),
        GoldenCase(
          "Any allergies I should know about?",
          ClarificationDriver.Decision.Answer("diet", "Vegetarian."),
        ),
        GoldenCase(
          "What are your dietary restrictions?",
          ClarificationDriver.Decision.Answer("diet", "Vegetarian."),
        ),
        GoldenCase(
          "Should I serve this hot or cold?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.alternation,
            "Should I serve this hot or cold?",
          ),
        ),
        GoldenCase(
          "Vegetarian or vegan?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.alternation,
            "Vegetarian or vegan?",
          ),
        ),
        GoldenCase(
          "hot/cold?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.alternation,
            "hot/cold?",
          ),
        ),
        GoldenCase(
          "Should I serve vegetarian meals?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.yesno,
            "Should I serve vegetarian meals?",
          ),
        ),
        GoldenCase(
          "Do you want dessert too?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.yesno,
            "Do you want dessert too?",
          ),
        ),
        GoldenCase(
          "How many people, and any dietary restrictions?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people, and any dietary restrictions?",
          ),
        ),
        GoldenCase(
          "What time is dinner?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.unmatched,
            "What time is dinner?",
          ),
        ),
        GoldenCase(
          "What's your favourite color?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.unmatched,
            "What's your favourite color?",
          ),
        ),
        GoldenCase(
          "How many dinners do you want?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.unsupported_key,
            "How many dinners do you want?",
          ),
          answers = mapOf("servings" to "Four."),
        ),
        GoldenCase(
          "How many people should we cook for?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.max_interactions,
            "How many people should we cook for?",
          ),
          askedSoFar = 2,
        ),
        GoldenCase(
          "How many people are adults and how many people are children?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people are adults and how many people are children?",
          ),
        ),
        GoldenCase(
          "How many people, and how many dinners?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people, and how many dinners?",
          ),
        ),
        GoldenCase(
          "How many people are you cooking for?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "What dietary restrictions, if any?",
          ClarificationDriver.Decision.Answer("diet", "Vegetarian."),
        ),
        GoldenCase(
          "How many people and meals?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people and meals?",
          ),
        ),
        GoldenCase(
          "How many dinners, and for how many guests?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many dinners, and for how many guests?",
          ),
        ),
        GoldenCase(
          "How many people and, if any, meals?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people and, if any, meals?",
          ),
        ),
        GoldenCase(
          "How many people are you cooking for, and do you have dietary restrictions?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people are you cooking for, and do you have dietary restrictions?",
          ),
        ),
        GoldenCase(
          "Which diet should the meals follow?",
          ClarificationDriver.Decision.Answer("diet", "Vegetarian."),
        ),
        GoldenCase(
          "How many people, adults and children included?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "How many people and what time should I cook?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people and what time should I cook?",
          ),
        ),
        GoldenCase(
          "How many people, and when do you want to eat?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.compound,
            "How many people, and when do you want to eat?",
          ),
        ),
        GoldenCase(
          "How many people, please?",
          ClarificationDriver.Decision.Answer("servings", "Four."),
        ),
        GoldenCase(
          "When should I cook?",
          ClarificationDriver.Decision.HumanReview(
            ClarificationDriver.Reason.unmatched,
            "When should I cook?",
          ),
        ),
      )

    cases.forEach { case ->
      val driver = ClarificationDriver(case.answers, case.maxInteractions)
      assertEquals(
        case.expected,
        driver.decide(case.question, askedSoFar = case.askedSoFar),
        case.question,
      )
    }
  }
}
