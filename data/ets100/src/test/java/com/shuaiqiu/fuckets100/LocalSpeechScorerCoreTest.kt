package com.shuaiqiu.fuckets100

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSpeechScorerCoreTest {

    @Test
    fun sentenceScoreUsesWordTimingsAndEmitsXml() {
        val json = """{"result":[
            {"word":"the","start":0.10,"end":0.30,"conf":0.95},
            {"word":"quick","start":0.34,"end":0.62,"conf":0.92},
            {"word":"brown","start":0.66,"end":0.94,"conf":0.90},
            {"word":"fox","start":0.98,"end":1.28,"conf":0.88}
        ]}"""
        val score = LocalSpeechScorerCore.score(
            targetText = "The quick brown fox.",
            resultJson = json,
            audioDurationSeconds = 1.8,
        )
        assertTrue(score.standardScore in 0.0..5.0)
        assertTrue(score.realScore in 0.0..1.0)
        assertEquals("read_sentence", score.category)
        assertTrue(score.detailJson.contains("accuracy_score"))
        assertTrue(score.xml.startsWith("<?xml"))
        assertTrue(score.xml.contains("<read_sentence"))
        assertTrue(score.xml.contains("content=\"The quick brown fox.\""))
    }

    @Test
    fun wordScoreUsesGrammarCategory() {
        val score = LocalSpeechScorerCore.score(
            targetText = "apple",
            resultJson = """{"result":[{"word":"apple","start":0.1,"end":0.6,"conf":0.93}]}""",
            audioDurationSeconds = 0.8,
            categoryHint = "read_word",
        )
        assertEquals("read_word", score.category)
        assertTrue(score.standardScore > 0.0)
        assertTrue(score.xml.contains("<read_word"))
        assertTrue(score.detailJson.contains("repeat_mode"))
    }

    @Test
    fun emptyRecognitionReturnsZeroWithoutFakeContent() {
        val score = LocalSpeechScorerCore.score(
            targetText = "hello world",
            resultJson = """{"result":[]}""",
            audioDurationSeconds = 1.0,
        )
        assertEquals(0.0, score.standardScore, 0.001)
        assertEquals(0.0, score.realScore, 0.001)
        assertTrue(score.xml.contains("<read_sentence"))
    }

    @Test
    fun contractionNormalizationKeepsAlignmentStable() {
        assertEquals(
            listOf("i", "can", "not", "go"),
            SpeechTextAligner.normalize("I can't go!"),
        )
        assertEquals(
            listOf("they", "have", "gone"),
            SpeechTextAligner.normalize("They've gone."),
        )
    }
}
