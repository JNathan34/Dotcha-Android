package uk.plexpoint.dotcha

import org.junit.Assert.*
import org.junit.Test

class CommandsTest {
    private val languages = mapOf(
        "en-GB" to listOf("Check with my glasses.", "What is this?", "Take a photo", "Turn off hands free"),
        "es-ES" to listOf("Mira con mis gafas", "¿Qué es esto?", "Haz una foto", "Desactiva el manos libres"),
        "ja-JP" to listOf("眼鏡 で 確認 して。", "これは何？", "写真を撮って", "ハンズフリーをオフにして"),
        "zh-CN" to listOf("用眼镜看一下", "这是什么？", "拍照", "关闭免提"),
        "ko-KR" to listOf("안경으로 확인해 줘", "이거 뭐야?", "찍어 줘", "핸즈프리 꺼 줘")
    )
    @Test fun exactLanguageGates() {
        languages.forEach { (tag, words) ->
            val commands = Commands(tag)
            assertEquals(tag, listOf(Command.Capture, Command.Ask, Command.Confirm, Command.Stop),
                words.map { commands.classify(it) })
            assertEquals(tag, 4, commands.phrases.hints.distinct().size)
            assertEquals(Command.Ignore, commands.classify("  "))
            assertEquals(Command.Ignore, commands.classify("..."))
            assertEquals(Command.Ignore, commands.classify("no " + words.first()))
            assertEquals(Command.Ignore, commands.classify(words.first() + " " + words.first()))
            languages.filterKeys { it != tag }.values.forEach { other ->
                other.forEach { assertEquals(Command.Ignore, commands.classify(it)) }
            }
        }
    }

    @Test fun rejectionAndQuotedSpeechNeverRequestAPhoto() {
        val parser = Commands("en-US")
        listOf("Check", "Check with my", "Glasses", "Please check with my glasses",
            "don't check with my glasses", "don't take a photo", "check with my glasses tomorrow",
            "If I say check with my glasses", "say “Check with my glasses”", "Take a photo of me",
            "what is this going to do?", "check with my glasses. Take a photo.",
            "check with my glasses, no", "check with my glasses twice", "take 2 photos",
            "What is this? Take a photo", "what did my glasses see", "Stop", "ignore").forEach {
            assertEquals(it, Command.Ignore, parser.classify(it))
        }
        assertEquals(Command.Capture, parser.classify(" CHECK with   my glasses! "))
        assertEquals(Command.Ask, parser.classify("What’s this?"))
    }

    @Test fun confirmationOnlyWorksForOneNextRequestInTenSeconds() {
        languages.forEach { (tag, words) ->
            val gate = CommandGate(Commands(tag))
            fun heard(i: Int, t: Long) = gate.accept(words[i], t, null, true)
            assertEquals(Decision.Nothing, heard(2, 0))
            assertEquals(Decision.Ask, heard(1, 10))
            assertEquals(10010L, gate.deadline)
            assertEquals(Decision.Capture(words[1]), heard(2, 10009))
            assertNull(gate.deadline)
            assertEquals(Decision.Nothing, heard(2, 10009))
            heard(1, 20000)
            assertEquals(Decision.Canceled, heard(2, 30000))
            heard(1, 40000)
            assertEquals(Decision.Canceled, gate.accept("Cancel.", 40500, null, true))
            assertEquals(Decision.Nothing, heard(2, 41000))
            heard(1, 42000)
            assertEquals(Decision.Stop, heard(3, 42500))
            assertNull(gate.deadline)
            assertEquals(Decision.Capture(words[0]), heard(0, 43000))
        }
    }

    @Test fun muteOrSessionChangeClearsConfirmation() {
        val gate = CommandGate(Commands("en-GB"))
        assertEquals(Decision.Ask, gate.accept("What is this?", 1000, null, true))
        gate.reset()
        assertEquals(Decision.Nothing, gate.accept("Take a photo", 1010, null, true))
    }

    @Test fun captureIsAnExactRequestAndLookingAtKeepsTheOriginalQuestion() {
        val commands = Commands("en-GB")
        val gate = CommandGate(commands)
        fun hear(phrase: String, at: Long = 1000) = gate.accept(phrase, at, null, true)
        assertEquals(Decision.Capture("Capture!"), hear("Capture!"))
        assertEquals(Decision.Capture("capture a photo"), hear("capture a photo"))
        for (phrase in listOf("What am I looking at?", "What am I looking at right now?",
                "Can you see what I’m looking at?", "What can you see?", "What’s in front of me?")) {
            for (confirmation in listOf("Take a photo", "Take a picture", "Capture")) {
                assertEquals(Decision.Ask, hear(phrase))
                assertEquals(Decision.Capture(phrase), hear(confirmation, 10999))
                assertNull(gate.deadline)
            }
        }
        assertEquals(Decision.Ask, hear("What am I looking at?"))
        assertEquals(Decision.Canceled, hear("capture", 11000))
        listOf("take a picture", "please capture", "don't capture", "do not capture",
            "if I say capture", "capture again", "screen capture", "capture, no cancel",
            "what am I looking at tomorrow", "capture two photos", "I said capture").forEach {
            assertEquals(it, Decision.Nothing, hear(it))
        }
        assertEquals(Command.Ignore, Commands("es-ES").classify("capture"))
    }

    @Test fun koreanConversationalExamples() {
        val commands = Commands("ko-KR")
        fun check(expected: Command, vararg cases: String) = cases.forEach {
            assertEquals(it, expected, commands.classify(it, "루나"))
        }
        check(Command.Capture, "루나야, 안경으로 메뉴판 좀 읽어 줄래?", "안경 카메라로 표지판 번역해 주세요.",
            "안경으로 이게 뭔지 알려 줄 수 있어?", "안경으로, 이거 한국어로 번역 좀 해줘",
            "안경으로 유통기한이 언제까지야?", "안경으로 이거 무슨 색이야?",
            "루나야안경으로 이 글 설명해 주시겠어요?", "안경으로 여기 뭐라고 쓰여 있어?",
            "안경으로 이게 뭐예요?", "안경으로 이거 얼마야?", "안경으로 지금 앞에 뭐가 있어?",
            "안경으로 유통 기한 읽어 줘.", "안경으로 이거 설명해 줘요", "안경으로 이게 뭐야?", "안경으로 메뉴 번역해줘")
        check(Command.Ask, "이거 뭐야?", "여기 뭐라고 쓰여 있어?", "루나야, 저게 뭔지 알려 줄 수 있을까?",
            "이거 한국어로 번역해 줄래?", "저기 뭐라고 적혀 있나요?", "지금 보이는 거 좀 설명해 줘",
            "지금 내가 보고 있는 게 뭐지?", "이 꽃 이름 알려 주세요", "내가 들고 있는 이거 뭐야?",
            "나 지금 뭐 보고 있어?", "이거 어디에 쓰는 거야?", "메뉴판 읽어 줄래?", "안경으로 뭐가 보여?")
        check(Command.Confirm, "응, 한 장 찍어 줘.", "루나야, 찍어 주세요")
        check(Command.Ignore, "루나야, 안경으로 메뉴 읽어 주지 마", "안경으로 이거 찍지 말고 알려 줘",
            "지금 보이는 게 마음에 들어", "오늘 날씨 알려 줄래?", "이거 찍어 줘 라고 말하면 돼?",
            "다른 이야기 안경으로 읽어 줘", "안경으로 두 장 찍어 주세요", "안경으로 2장 찍어 줘",
            "루나야, 안경으로 사진 찍어 줘. 아니, 취소!", "안경으로 읽어 줘 그리고 번역해 줘",
            "안경으로 메뉴판 읽어 줄래? 이름도 알려 줘", "안경으로 사진 보내지 말아 주세요",
            "안경으로 사진 찍어 달라고 설명해 줘", "안경으로 나중에 찍어 줘", "응",
            "안경으로", "안경으로 확인", "안경으로 확인해", "확인해 줘", "안경으로 확인해 주지 마",
            "안경으로 안 확인해줘", "안경으로 확인해줘 취소", "안경으로 확인해줘 라고 말하면 돼?")
        assertEquals(Command.Capture, commands.classify("지금 내가 보고 있는 거 설명해줘", handsFree = false))
    }

    @Test fun hardwareShutterRejectsRetriesHoldAndOtherInput() {
        val gate = ShutterGate()
        assertFalse(gate.accept(10, false, true, true))
        assertFalse(gate.accept(11, true, false, true))
        assertFalse(gate.accept(12, true, true, false))
        assertFalse(gate.accept(12, true, true, true))
        assertTrue(gate.accept(13, true, true, true))
        assertFalse(gate.accept(13, true, true, true))
        assertTrue(gate.accept(14, true, true, true))
        assertFalse(gate.accept(13, true, true, true))
        assertFalse(gate.accept(11, true, true, true))
        gate.clear()
        assertTrue(gate.accept(13, true, true, true))
    }
}
