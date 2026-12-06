package app.drivr.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAssistantTest {
  private var t = 1_000L
  private val ran = mutableListOf<VoiceCommand>()
  private var asks = false
  private val picks = mutableListOf<Int?>()
  private var speaking = false
  private val assistant =
      VoiceAssistant(
          CommandGrammar.ENGLISH,
          { c, pick -> ran += c; picks += pick; VoiceReply("done $c", asks = asks) },
          now = { t },
          isSpeaking = { speaking },
      ).apply { setListening(true) }

  @Test
  fun off_hears_nothing() {
    assistant.setListening(false)
    assertFalse(assistant.onResult("hey driver mute"))
    assertEquals(VoiceUi.Off, assistant.ui)
    assertTrue(ran.isEmpty())
  }

  @Test
  fun wake_and_command_in_one_breath() {
    assistant.onResult("hey driver avoid tolls")
    assertEquals(listOf(VoiceCommand.AVOID_TOLLS), ran)
    val ui = assistant.ui as VoiceUi.Answer
    assertEquals("done AVOID_TOLLS", ui.reply.text)
    assertEquals("avoid tolls", ui.heard)
  }

  @Test
  fun wake_then_command() {
    assertTrue(assistant.onPartial("hey driver"))
    assertTrue(assistant.ui is VoiceUi.Awake)
    assertFalse("no second beep", assistant.onResult("hey driver"))
    t += 2_000
    assistant.onResult("next turn")
    assertEquals(listOf(VoiceCommand.NEXT_TURN), ran)
  }

  @Test
  fun command_without_wake_is_ignored() {
    assistant.onResult("avoid tolls")
    assertTrue(ran.isEmpty())
    assertEquals(VoiceUi.Waiting, assistant.ui)
  }

  @Test
  fun listening_times_out() {
    assistant.onResult("hey driver")
    t += VoiceAssistant.AWAKE_MS + 1
    assistant.onResult("avoid tolls")
    assertTrue(ran.isEmpty())
    assertEquals(VoiceUi.Waiting, assistant.ui)
  }

  @Test
  fun not_understood_shows_examples() {
    assistant.onResult("hey driver")
    assistant.onResult("bananas")
    assertEquals(VoiceUi.Help("bananas", t + VoiceAssistant.HELP_MS), assistant.ui)
  }

  @Test
  fun bare_yes_answers_only_a_question() {
    asks = true
    assistant.onResult("hey driver end trip")
    asks = false
    t += 3_000
    assistant.onResult("yes")
    assertEquals(listOf(VoiceCommand.STOP_NAVIGATION, VoiceCommand.YES), ran)
    // No question open any more: a bare "yes" in conversation does nothing.
    t += 1_000
    assistant.onResult("yes")
    assertEquals(2, ran.size)
  }

  @Test
  fun yes_after_the_question_expired_is_ignored() {
    asks = true
    assistant.onResult("hey driver end trip")
    t += VoiceAssistant.FOLLOW_UP_MS + 1
    assistant.onResult("yes")
    assertEquals(listOf(VoiceCommand.STOP_NAVIGATION), ran)
  }

  @Test
  fun tap_to_talk_and_cancel() {
    assistant.tapToTalk()
    assertTrue(assistant.ui is VoiceUi.Awake)
    assistant.onResult("never mind")
    assertEquals(VoiceUi.Waiting, assistant.ui)
    // The view model hears it too, to close a list that voice opened.
    assertEquals(listOf(VoiceCommand.CANCEL), ran)
  }

  @Test
  fun help() {
    assistant.onResult("hey driver what can i say")
    assertTrue(assistant.ui is VoiceUi.Help)
  }

  @Test
  fun answer_card_closes_by_itself() {
    assistant.onResult("hey driver mute")
    t += VoiceAssistant.ANSWER_MS
    assistant.expire()
    assertEquals(VoiceUi.Waiting, assistant.ui)
  }

  /** "Hey Drivr, fuel" → Drivr reads the list → "the second one" → "yes", all without touching. */
  @Test
  fun pick_from_a_list_without_wake_phrase() {
    asks = true
    assistant.onResult("hey driver fuel")
    t += 2_000
    assistant.onResult("the second one")
    t += 2_000
    assistant.onResult("yes")
    assertEquals(listOf(VoiceCommand.FIND_FUEL, VoiceCommand.PICK, VoiceCommand.YES), ran)
    assertEquals(listOf(null, 2, null), picks)
  }

  @Test
  fun add_with_a_number_in_one_go() {
    asks = true
    assistant.onResult("hey driver fuel")
    t += 1_000
    assistant.onResult("add the third one")
    assertEquals(VoiceCommand.ADD_STOP, ran.last())
    assertEquals(3, picks.last())
  }

  /** Reading three results takes longer than the answer window: it only starts once Drivr is quiet. */
  @Test
  fun answer_window_waits_for_the_readout() {
    asks = true
    assistant.onResult("hey driver fuel")
    speaking = true
    repeat(30) {
      t += 500
      assistant.expire()
    } // 15 s of talking
    speaking = false
    t += 4_000
    assistant.expire()
    assistant.onResult("first")
    assertEquals(VoiceCommand.PICK, ran.last())
    assertEquals(1, picks.last())
  }

  @Test
  fun numbers_without_a_question_do_nothing() {
    assistant.onResult("the second one")
    assertTrue(ran.isEmpty())
  }

  @Test
  fun dictation_card() {
    assistant.startDictation()
    assertEquals(VoiceUi.Dictating("", ready = false), assistant.ui)
    assistant.dictationPreparing("Heard nothing")
    assertEquals(VoiceUi.Dictating("", ready = false, note = "Heard nothing"), assistant.ui)
    assistant.dictationReady()
    assistant.onDictationPartial("albert heijn")
    assertEquals(VoiceUi.Dictating("albert heijn", ready = true, note = "Heard nothing"), assistant.ui)
    assistant.endDictation(VoiceReply("Looking for albert heijn"))
    assertTrue(assistant.ui is VoiceUi.Answer)
  }

  /** After "I didn't catch that" a bare "navigate to" tries again without the wake phrase. */
  @Test
  fun navigate_to_again_after_a_failure() {
    asks = true
    assistant.onResult("hey driver navigate to")
    t += 3_000
    assistant.onResult("navigate to")
    assertEquals(listOf(VoiceCommand.DESTINATION, VoiceCommand.DESTINATION), ran)
  }
}
