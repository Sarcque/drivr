package app.drivr.voice

import app.drivr.R
import app.drivr.i18n.L10n

/** What the card says when dictation gives up: the reason in words, plus which engine and code. */
object DictationText {
  fun note(why: DictationFlow.Retry): String? =
      when (why) {
        DictationFlow.Retry.NONE -> null
        DictationFlow.Retry.SILENCE -> L10n.s(R.string.voice_dict_retry_silence)
        DictationFlow.Retry.MIC -> L10n.s(R.string.voice_dict_retry_mic)
        DictationFlow.Retry.ENGINE -> L10n.s(R.string.voice_dict_retry_engine)
      }

  /** The reason, spoken and shown without the technical part. */
  fun reason(e: SpeechError): String =
      L10n.s(
          when (e.kind) {
            SpeechErrorKind.PERMISSION -> R.string.voice_dict_perm
            SpeechErrorKind.MIC_BUSY -> R.string.voice_dict_busy
            SpeechErrorKind.LANGUAGE -> R.string.voice_dict_language
            SpeechErrorKind.NETWORK -> R.string.voice_dict_network
            SpeechErrorKind.NO_SPEECH -> R.string.voice_dict_silence
            SpeechErrorKind.NO_MATCH -> R.string.voice_dict_nomatch
            SpeechErrorKind.OTHER -> R.string.voice_dict_other
          })

  /** "No speech engine for this language (android-on-device, error 13)": for the card. */
  fun shown(f: DictationOutcome.Failed): String {
    val tech = listOfNotNull(f.source, f.error.code?.let { L10n.s(R.string.voice_dict_code, it) }, f.error.detail).joinToString(", ")
    return L10n.s(R.string.voice_dict_with_tech, reason(f.error), tech)
  }
}
