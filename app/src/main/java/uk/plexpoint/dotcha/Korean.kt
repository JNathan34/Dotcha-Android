package uk.plexpoint.dotcha

// Local grammar and exclusion lists ported from incago/Dotcha's KoreanCommand.
internal object Korean {
    private val cameraScopes = listOf("안경으로", "안경카메라로", "안경사진으로")
    private val currentView = listOf("지금내가보고있는", "지금보이는")
    private val visualSubjects = listOf(
        "이거", "이게", "이건", "이것", "저거", "저게", "저건", "저것", "여기", "저기", "사진",
        "내앞에", "눈앞에", "앞에있는", "내가보는", "내가보고있는", "지금보고있는", "지금내앞에",
        "지금눈앞에", "지금이거", "지금이게", "지금여기", "뭐라고", "뭐라적", "뭐라쓰", "뭐라써",
        "지금내가뭘보고", "지금내가뭐보고", "나지금뭐보고", "나지금뭘보고", "내가들고있는", "손에든", "앞에뭐", "지금앞에",
        "메뉴판", "표지판", "간판", "안내문", "이글", "이문장", "이사진", "이물건", "이제품",
        "이표지판", "이메뉴", "이약", "이꽃", "이식물", "이건물", "이색", "이숫자", "유통기한", "소비기한"
    )
    private val actions = listOf("읽어", "찍어", "알려", "번역해", "설명해", "확인해",
                                  "분석해", "봐", "찾아", "해석해", "묘사해", "구분해", "보내")
    private val requests = listOf(
        "줘", "줘요", "주세요", "주시겠어요", "주겠어", "주겠어요", "줄래", "줄래요",
        "줄수있어", "줄수있어요", "줄수있을까", "줄수있을까요", "주실래요", "주실수있나요"
    )
    private val questions = listOf(
        "뭐야", "뭐지", "뭘까", "뭔데", "뭐예요", "뭐에요", "뭔가요", "뭡니까", "뭔지알겠어",
        "뭐라고써있어", "뭐라고쓰여있어", "뭐라고적혀있어", "뭐라써있어", "뭐라적혀있어",
        "뭐라고써있나요", "뭐라고적혀있나요", "뭐라고쓰여있나요",
        "뭐라고써있지", "뭐라고적혀있지", "뭐라고쓰여있지", "뭐라고써있어요", "뭐라고적혀있어요", "뭐라고쓰여있어요",
        "뭐보고있어", "뭘보고있어", "뭐가있어", "뭐가있지", "뭐가있나요", "어디에쓰는거야",
        "무슨색이야", "무슨색이지", "무슨색인가요", "어떤색이야", "무슨뜻이야", "무슨말이야",
        "뭐하는거야", "어디야", "얼마야", "몇개야", "몇개보여", "어떤거야",
        "언제까지야", "언제까지지", "언제까지예요", "언제까지인가요", "얼마예요"
    )
    private val clarifyEndings = listOf(
        "보여줘", "볼래", "읽어볼래", "읽을수있어", "볼수있어", "보여", "보여요",
        "보이나요", "어때", "어때요", "번역좀", "읽어봐", "설명좀", "번역가능해"
    )
    private val excluded = listOf(
        "지마", "지말", "말아", "말고", "말자", "마세요", "취소", "필요없", "안찍", "싫어",
        "하지않", "그만", "찍지", "보내지", "보내면안", "아니", "아냐", "없이", "않", "안보내", "안해",
        "안확인", "안읽", "안봐", "안알려", "안돼", "안되", "금지", "거절", "절대", "나중에", "다음에",
        "한꺼번에", "여러장", "두장", "세장", "네장", "몇장", "연속", "장씩", "그리고", "대신", "말하면",
        "라고", "라는", "라며", "했는데", "했다고", "예시", "예를들어", "따라해"
    )

    fun classify(raw: String, name: String?, handsFree: Boolean): Command {
        var phrase = raw.trim { it.isWhitespace() || it in ".!?。？！" }
        if (!name.isNullOrBlank()) {
            for (address in listOf(name + "야", name + "아", name)) {
                if (!phrase.startsWith(address)) continue
                val rest = phrase.drop(address.length)
                if (address != name || rest.firstOrNull()?.let { it.isWhitespace() || it in ",，" } == true) {
                    phrase = rest.trimStart { it.isWhitespace() || it in ",，" }
                    break
                }
            }
        }
        var input = phrase.filterNot { it.isWhitespace() }
        for (scope in cameraScopes + listOf("응", "네", "그래")) {
            if (input.startsWith("$scope,") || input.startsWith("$scope，")) input = input.removeRange(scope.length, scope.length + 1)
        }
        if (input.length !in 1..48 || !input.all { it.isLetterOrDigit() }) return Command.Ignore
        if (listOf("핸즈프리", "핸즈프리모드", "핸드프리").any { prefix ->
            listOf("꺼", "꺼줘", "꺼줘요", "꺼주세요", "끄기", "종료", "종료해줘", "중지", "그만").any { input == prefix + it }
        }) return Command.Stop
        val confirmation = input.removePrefix(listOf("응", "네", "그래").firstOrNull(input::startsWith) ?: "")
        if (confirmation in setOf("찍어", "찍어줘", "찍어줘요", "찍어주세요", "사진찍어줘", "한장찍어줘",
                "사진한장찍어줘", "사진보내줘", "촬영해줘", "찍어서보내줘")) return Command.Confirm
        val scope = cameraScopes.firstOrNull(input::startsWith)
        val body = input.drop(scope?.length ?: 0).replace("좀해", "해")
        val checked = body.replace("뭐라고", "뭐라")
        if (cameraScopes.any(body::contains) || excluded.any(checked::contains) ||
            (body.any(Char::isDigit) && body.contains("장"))) return Command.Ignore
        val current = currentView.any(body::startsWith)
        if (scope == null && !current && !visualSubjects.any(body::startsWith)) return Command.Ignore
        val request = requests.firstOrNull(body::endsWith)
        val action = request?.let { actions.firstOrNull(body.dropLast(it.length)::endsWith) }
        val question = questions.firstOrNull(body::endsWith)
        val endingLength = when {
            action != null -> action.length + request.length
            question != null -> question.length
            clarifyEndings.any(body::endsWith) -> return Command.Ask
            else -> return Command.Ignore
        }
        val subject = body.dropLast(endingLength)
        if (listOf("줘", "주세요", "줄래", "뭐야", "뭐지", "주겠어", "보여줘").any(subject::contains)) return Command.Ignore
        return if (scope != null || current && !handsFree) Command.Capture else Command.Ask
    }
}
